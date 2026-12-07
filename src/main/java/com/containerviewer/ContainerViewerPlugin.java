package com.containerviewer;

import com.google.inject.Provides;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.MenuAction;
import net.runelite.api.Player;
import net.runelite.api.WorldView;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.ItemDespawned;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetUtil;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.RuneScapeProfileChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.http.api.item.ItemPrice;

@Slf4j
@PluginDescriptor(
	name = "Container Viewer",
	description = "Shows the contents of bags, sacks, pouches and boxes when you hover over them",
	tags = {"looting", "bag", "sack", "pouch", "box", "barrel", "basket", "quiver", "tooltip", "storage"}
)
public class ContainerViewerPlugin extends Plugin
{
	private static final String STORAGE_PREFIX = "contents_";

	/** Where the bolt slot numbers the pouch has given away are kept. */
	private static final String BOLT_SLOTS_KEY = "boltSlots";

	/** Set once the rename has been explained, so it is only ever said one time. */
	private static final String RENAME_NOTICE_KEY = "renameNotice";

	private static final String RENAME_NOTICE =
		"Looting Bag Viewer is now Container Viewer: it shows the contents of every container in "
			+ "the game, with a toggle for each one in the plugin settings.";

	/** Clicks on the container itself that move things rather than list them. */
	private static final String FILL = "Fill";
	private static final String EMPTY = "Empty";

	/** Clicks that have nothing to do with the contents, so they do not arm a listing. */
	private static final String DROP = "Drop";
	private static final String EXAMINE = "Examine";

	/** The listing is written in one go, so it is taken once no more lines are coming. */
	private static final int LISTING_TICKS = 2;

	/** How long to let the inventory catch up with a fill, an empty or a pickup. */
	private static final int TRANSFER_TIMEOUT_TICKS = 3;
	private static final int PICKUP_TIMEOUT_TICKS = 50;

	/** Using an item on a container can ask how many, so the answer is waited on for a while. */
	private static final int USE_ON_TIMEOUT_TICKS = 50;


	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private ConfigManager configManager;

	@Inject
	private ItemManager itemManager;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private ContainerViewerOverlay overlay;

	/**
	 * What each container holds, by container key. A container missing from here has never told us
	 * what is in it. Only the ones the game does not keep in varbits are in here, since those are
	 * read straight off the varbits whenever they are shown.
	 */
	private final Map<String, Map<Integer, Integer>> contents = new HashMap<>();

	private Map<Integer, Integer> inventory = new HashMap<>();

	/** The listing being read out of the chat, kept in the order the game lists it. */
	private Container reading;
	private Map<Integer, Integer> readingItems;
	private boolean readingEmpty;
	private int readingTick;

	/** A container that was opened and may turn out to be empty, which the server does not say. */
	private Container awaiting;
	private int awaitingTick;

	/** Items on their way into a container, or out of it, and which way round. */
	private Container transfer;
	private int transferItem;
	private boolean filling;
	private int transferTick;
	private int transferTimeout;

	/** The one item a transfer is about, when it is an item used on the container, or -1. */
	private int transferOnly = -1;

	/** The tick each server-sent container last arrived on, by container key. */
	private final Map<String, Integer> sentTick = new HashMap<>();

	/** Something clicked on the ground that an open container may take instead of the inventory. */
	private PendingPickup pendingPickup;

	/** Item names from listings, worked out once each. */
	private final Map<String, Integer> itemsByName = new HashMap<>();

	/** Whether the rename is still waiting to be said. */
	private boolean noticePending;

	@Override
	protected void startUp()
	{
		overlayManager.add(overlay);
		loadBoltSlots();
		clientThread.invoke(() ->
		{
			if (client.getGameState() == GameState.LOGGED_IN)
			{
				loadContents();
				inventory = countItems(client.getItemContainer(InventoryID.INV));
			}
		});
	}

	@Override
	protected void shutDown()
	{
		overlayManager.remove(overlay);
		contents.clear();
		inventory = new HashMap<>();
		clearPending();
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		// Tick counts start over on login, so anything still pending would never time out
		if (event.getGameState() != GameState.LOGGED_IN)
		{
			clearPending();
		}

		if (event.getGameState() == GameState.LOGIN_SCREEN)
		{
			inventory = new HashMap<>();
		}

		if (event.getGameState() == GameState.LOGGED_IN)
		{
			// Said on the first tick instead of here, where the chat is not ready to take it yet
			Boolean said = configManager.getConfiguration(ContainerViewerConfig.GROUP,
				RENAME_NOTICE_KEY, Boolean.class);
			noticePending = said == null || !said;
		}
	}

	/** Tells the player the plugin used to be called something else, the one time. */
	private void sayRenameOnce()
	{
		noticePending = false;
		configManager.setConfiguration(ContainerViewerConfig.GROUP, RENAME_NOTICE_KEY, true);
		client.addChatMessage(ChatMessageType.CONSOLE, "", RENAME_NOTICE, null);
	}

	@Subscribe
	public void onRuneScapeProfileChanged(RuneScapeProfileChanged event)
	{
		loadContents();
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		if (event.getContainerId() == InventoryID.INV)
		{
			onInventoryChanged(countItems(event.getItemContainer()));
			return;
		}

		// A container the server sends in full, which is as good as it gets
		for (Container container : Containers.ALL)
		{
			if (container.source == Container.Source.CONTAINER
				&& container.inventoryId == event.getContainerId())
			{
				if (awaiting == container)
				{
					awaiting = null;
				}

				// What the server says is exact, so nothing followed from the inventory this tick
				// should be counted on top of it
				sentTick.put(container.key, client.getTickCount());
				if (transfer == container)
				{
					transfer = null;
				}

				setContents(container, countItems(event.getItemContainer()));
				return;
			}
		}
	}

	private void onInventoryChanged(Map<Integer, Integer> updated)
	{
		// Items that left the inventory in the moment a container was filled went into it, and items
		// that arrived in the moment it was emptied came out of it
		if (transfer != null)
		{
			boolean moved = false;
			for (int item : candidates(transfer))
			{
				int change = inventory.getOrDefault(item, 0) - updated.getOrDefault(item, 0);
				// Which way the count went is what says this was the container's doing, and the
				// container gains exactly what the inventory lost
				if (filling ? change > 0 : change < 0)
				{
					add(transfer, transferItem, item, change);
					moved = true;
				}
			}

			// An item used on a container goes in once, so it is not counted again if more of it
			// leaves the inventory some other way afterwards
			if (moved && transferOnly != -1)
			{
				transfer = null;
			}
		}
		else
		{
			// Whatever leaves the inventory while a container's own deposit screen is up went in it
			Container depositing = depositingInto();
			if (depositing != null)
			{
				int carried = carried(depositing);
				for (Map.Entry<Integer, Integer> entry : inventory.entrySet())
				{
					int lost = entry.getValue() - updated.getOrDefault(entry.getKey(), 0);
					if (lost > 0 && !depositing.holds(entry.getKey()))
					{
						add(depositing, carried, entry.getKey(), lost);
					}
				}
			}
		}

		inventory = updated;
	}

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		if (reading == null || event.getType() != ChatMessageType.GAMEMESSAGE)
		{
			return;
		}

		String message = Listing.clean(event.getMessage());

		// Every container has its own way of saying there is nothing in there to list
		if (Listing.saysNothing(message))
		{
			readingEmpty = true;
			return;
		}

		// A listing is sometimes a line per item and sometimes one line of them all
		for (String part : Listing.parts(message))
		{
			readLine(reading, part);
		}
	}

	/**
	 * Takes one listed item off a line of a listing. Lines that name no item are left alone, since
	 * a listing comes wrapped in wording that differs from container to container.
	 */
	private void readLine(Container container, String part)
	{
		String line = part.trim();
		if (line.isEmpty())
		{
			return;
		}

		int quantity = Listing.number(line);

		// A container that holds the one kind of item has no need to name it, so a line that is
		// only a number is that many of what it takes
		if (container.accepted != null && container.accepted.length == 1)
		{
			if (quantity > 0)
			{
				readingItems.put(container.accepted[0], quantity);
			}
			return;
		}

		int item = Listing.item(line, name -> itemNamed(container, name));
		if (item != -1)
		{
			readingItems.merge(item, Math.max(quantity, 1), Integer::sum);
		}
	}

	@Subscribe
	public void onMenuOptionClicked(MenuOptionClicked event)
	{
		MenuAction action = event.getMenuAction();

		// Anything but answering how many leaves an item used on a container behind
		if (transfer != null && transferOnly != -1 && !isAnswer(event))
		{
			transfer = null;
		}

		if (action == MenuAction.CC_OP || action == MenuAction.CC_OP_LOW_PRIORITY
			|| action == MenuAction.WIDGET_TARGET_ON_WIDGET)
		{
			onContainerClicked(event);
			return;
		}

		if (isGroundItem(action) && "Take".equals(event.getMenuOption()))
		{
			onGroundItemTaken(event);
		}
	}

	private void onContainerClicked(MenuOptionClicked event)
	{
		Widget widget = event.getWidget();
		if (widget == null)
		{
			return;
		}

		int itemId = widget.getItemId();
		Container container = Containers.of(itemId);
		if (container == null || !enabled(container) || container.source == Container.Source.VARBITS)
		{
			return;
		}

		String option = event.getMenuOption();
		Widget selected = client.getSelectedWidget();
		boolean usedOn = selected != null && container.takes(selected.getItemId());

		if (usedOn || FILL.equals(option))
		{
			// The server sends most of its own containers in full, so only the rest are followed
			if (container.isFollowed())
			{
				startTransfer(container, itemId, true);
				if (usedOn && container.followed)
				{
					transferOnly = selected.getItemId();
					transferTimeout = USE_ON_TIMEOUT_TICKS;
				}
			}
			return;
		}

		if (EMPTY.equals(option))
		{
			if (container.source != Container.Source.CHAT)
			{
				return;
			}

			// Emptying into an open bank always finds room, so the whole lot goes
			if (isBankOpen())
			{
				setContents(container, new LinkedHashMap<>());
			}
			else
			{
				startTransfer(container, itemId, false);
			}
			return;
		}

		if (DROP.equals(option) || EXAMINE.equals(option))
		{
			return;
		}

		if (container.source == Container.Source.CHAT)
		{
			// Whatever this click was, if it ends up listing the container the listing is read. One
			// that lists nothing simply never arrives
			reading = container;
			readingItems = new LinkedHashMap<>();
			readingEmpty = false;
			readingTick = client.getTickCount();
			return;
		}

		// An empty container of the server's own is sent as nothing at all, so a first look inside
		// that brings no contents with it is what says it is empty
		if (!contents.containsKey(container.key))
		{
			awaiting = container;
			awaitingTick = client.getTickCount();
		}
	}

	private void onGroundItemTaken(MenuOptionClicked event)
	{
		int itemId = event.getId();

		for (Container container : Containers.ALL)
		{
			if (!container.isFollowed() || !container.takes(itemId) || !enabled(container))
			{
				continue;
			}

			// Only an open container takes what you pick up, and only while you carry it
			int carried = carried(container);
			if (carried == -1 || !container.isOpen(carried))
			{
				continue;
			}

			WorldView worldView = client.getWorldView(event.getMenuEntry().getWorldViewId());
			if (worldView == null)
			{
				return;
			}

			pendingPickup = new PendingPickup(
				container,
				itemId,
				WorldPoint.fromScene(worldView, event.getParam0(), event.getParam1(), worldView.getPlane()),
				client.getTickCount(),
				inventory.getOrDefault(itemId, 0));
			return;
		}
	}

	@Subscribe
	public void onItemDespawned(ItemDespawned event)
	{
		PendingPickup pickup = pendingPickup;
		if (pickup == null || pickup.despawnTick != -1 || event.getItem().getId() != pickup.itemId)
		{
			return;
		}

		WorldPoint location = event.getTile().getWorldLocation();
		if (!location.equals(pickup.location))
		{
			return;
		}

		// Only ours if we are the one standing on it, not someone else taking it from under us
		Player player = client.getLocalPlayer();
		if (player == null || !player.getWorldLocation().equals(location))
		{
			return;
		}

		pickup.quantity = event.getItem().getQuantity();
		pickup.despawnTick = client.getTickCount();
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		int tick = client.getTickCount();

		if (noticePending)
		{
			sayRenameOnce();
		}

		// The bolt pouch only says which bolt a slot holds while it is open
		BoltPouch boltPouch = Containers.boltPouch();
		if (boltPouch.isOpen(client) && boltPouch.learn(client))
		{
			saveBoltSlots();
			overlay.invalidate();
		}

		if (reading != null && tick - readingTick >= LISTING_TICKS)
		{
			// A click that listed nothing leaves what we had rather than claiming it is empty
			if (!readingItems.isEmpty() || readingEmpty)
			{
				setContents(reading, readingItems);
			}

			reading = null;
			readingItems = null;
		}

		if (awaiting != null && tick - awaitingTick >= LISTING_TICKS)
		{
			if (!contents.containsKey(awaiting.key))
			{
				setContents(awaiting, new LinkedHashMap<>());
			}

			awaiting = null;
		}

		if (transfer != null && tick - transferTick > transferTimeout)
		{
			transfer = null;
		}

		PendingPickup pickup = pendingPickup;
		if (pickup == null)
		{
			return;
		}

		if (pickup.despawnTick == -1)
		{
			if (tick - pickup.clickTick > PICKUP_TIMEOUT_TICKS)
			{
				pendingPickup = null;
			}
			return;
		}

		// Give the inventory a tick to catch up. If the item is not in there, the container took it
		if (tick > pickup.despawnTick)
		{
			int gained = inventory.getOrDefault(pickup.itemId, 0) - pickup.inventoryBefore;
			int carried = carried(pickup.container);
			if (gained <= 0 && carried != -1 && pickup.container.isOpen(carried))
			{
				add(pickup.container, carried, pickup.itemId, pickup.quantity);
			}

			pendingPickup = null;
		}
	}

	/**
	 * What the container holds, or null if it has never said. Read straight off the varbits for the
	 * containers the game keeps that way, since those cannot be out of date.
	 */
	List<Item> getContents(Container container)
	{
		Map<Integer, Integer> items;

		if (container.source == Container.Source.VARBITS)
		{
			items = new LinkedHashMap<>();
			if (!container.varbits.read(client, items))
			{
				// Part of it cannot be named yet, so say nothing rather than show a short list
				return null;
			}
		}
		else
		{
			items = contents.get(container.key);
			if (items == null)
			{
				return null;
			}
		}

		List<Item> stacks = new ArrayList<>(items.size());
		for (Map.Entry<Integer, Integer> entry : items.entrySet())
		{
			stacks.add(new Item(entry.getKey(), entry.getValue()));
		}
		return stacks;
	}

	boolean enabled(Container container)
	{
		Boolean enabled = configManager.getConfiguration(ContainerViewerConfig.GROUP, container.key, Boolean.class);
		return enabled == null || enabled;
	}

	private void startTransfer(Container container, int itemId, boolean filling)
	{
		this.transfer = container;
		this.transferItem = itemId;
		this.filling = filling;
		this.transferTick = client.getTickCount();
		this.transferTimeout = TRANSFER_TIMEOUT_TICKS;
		this.transferOnly = -1;
	}

	/**
	 * The followed container whose deposit screen is open, if any. Only one that is carried counts,
	 * and only once it has been looked inside, since otherwise what it already held is unknown.
	 */
	private Container depositingInto()
	{
		for (Container container : Containers.ALL)
		{
			if (!container.followed || container.interfaceId == 0 || !enabled(container))
			{
				continue;
			}

			Widget widget = client.getWidget(container.interfaceId);
			if (widget != null && !widget.isHidden() && carried(container) != -1)
			{
				return container;
			}
		}
		return null;
	}

	/** Whether a click is an answer to a chatbox question, such as how many to put in. */
	private static boolean isAnswer(MenuOptionClicked event)
	{
		if (event.getMenuAction() == MenuAction.WIDGET_CONTINUE)
		{
			return true;
		}

		Widget widget = event.getWidget();
		if (widget == null)
		{
			return false;
		}

		int group = WidgetUtil.componentToInterface(widget.getId());
		return group == InterfaceID.CHATBOX || group == InterfaceID.CHATMENU;
	}

	/**
	 * The items a change in the inventory could have been about. A container with a short enough
	 * list of what it takes is followed by that; for the rest, only what it was last seen holding
	 * can be told apart from the rest of the inventory.
	 */
	private Iterable<Integer> candidates(Container container)
	{
		if (transferOnly != -1)
		{
			return Collections.singletonList(transferOnly);
		}

		if (container.accepted != null)
		{
			List<Integer> accepted = new ArrayList<>(container.accepted.length);
			for (int item : container.accepted)
			{
				accepted.add(item);
			}
			return accepted;
		}

		Map<Integer, Integer> held = contents.get(container.key);
		return held == null ? Collections.emptyList() : new ArrayList<>(held.keySet());
	}

	/**
	 * Moves an item in or out of what a container is holding, within what the container holds, so a
	 * fill that was partly refused for want of room is not counted past the top.
	 */
	private void add(Container container, int carried, int item, int quantity)
	{
		Map<Integer, Integer> held = contents.get(container.key);

		// Without a listing to go on, a count of our own would be a guess, and a count the server
		// sent this tick already has the change in it
		if (held == null || quantity == 0
			|| sentTick.getOrDefault(container.key, -1) == client.getTickCount())
		{
			return;
		}

		Map<Integer, Integer> updated = new LinkedHashMap<>(held);
		int total = Math.max(0, updated.getOrDefault(item, 0) + quantity);

		int perItem = container.perItem(carried);
		if (perItem > 0)
		{
			total = Math.min(perItem, total);
		}

		if (total == 0)
		{
			updated.remove(item);
		}
		else
		{
			updated.put(item, total);
		}

		setContents(container, updated);
	}

	private void setContents(Container container, Map<Integer, Integer> items)
	{
		if (items.equals(contents.get(container.key)))
		{
			return;
		}

		log.debug("{} now holds {}", container.name, items);
		contents.put(container.key, Collections.unmodifiableMap(items));
		overlay.invalidate();
		saveContents(container);
	}

	/** The form of the container being carried, or -1 if it is not on us. */
	private int carried(Container container)
	{
		for (int item : inventory.keySet())
		{
			if (container.holds(item))
			{
				return item;
			}
		}
		return -1;
	}

	private boolean isBankOpen()
	{
		Widget bank = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
		return bank != null && !bank.isHidden();
	}

	private void clearPending()
	{
		noticePending = false;
		reading = null;
		readingItems = null;
		awaiting = null;
		transfer = null;
		transferOnly = -1;
		pendingPickup = null;
		sentTick.clear();
	}

	/**
	 * The item a listed name is. The container's own list is looked at first, both because it is
	 * quick and because it keeps a name the game words oddly out of trouble. The container itself
	 * is never one of them, so a listing that names it is not read as holding one.
	 */
	private int itemNamed(Container container, String name)
	{
		String wanted = name.trim();
		if (wanted.isEmpty())
		{
			return -1;
		}

		if (container.accepted != null)
		{
			for (int item : container.accepted)
			{
				if (wanted.equalsIgnoreCase(itemManager.getItemComposition(item).getName()))
				{
					return item;
				}
			}
			return -1;
		}

		Integer known = itemsByName.get(wanted.toLowerCase());
		int found = known != null ? known : search(wanted);

		return found != -1 && !container.holds(found) ? found : -1;
	}

	/** Looks a name up in the game's own item names, and remembers what it finds either way. */
	private int search(String wanted)
	{
		int found = -1;
		for (ItemPrice match : itemManager.search(wanted))
		{
			if (wanted.equalsIgnoreCase(match.getName()))
			{
				found = match.getId();
				break;
			}
		}

		itemsByName.put(wanted.toLowerCase(), found);
		return found;
	}

	private static boolean isGroundItem(MenuAction action)
	{
		switch (action)
		{
			case GROUND_ITEM_FIRST_OPTION:
			case GROUND_ITEM_SECOND_OPTION:
			case GROUND_ITEM_THIRD_OPTION:
			case GROUND_ITEM_FOURTH_OPTION:
			case GROUND_ITEM_FIFTH_OPTION:
				return true;
			default:
				return false;
		}
	}

	private static Map<Integer, Integer> countItems(ItemContainer container)
	{
		Map<Integer, Integer> counts = new LinkedHashMap<>();
		if (container != null)
		{
			for (Item item : container.getItems())
			{
				if (item.getId() > 0 && item.getQuantity() > 0)
				{
					counts.merge(item.getId(), item.getQuantity(), Integer::sum);
				}
			}
		}
		return counts;
	}

	/**
	 * The bolt slot numbers are the game's, not an account's, so they are kept outside the profile
	 * and stay learned for every character.
	 */
	private void loadBoltSlots()
	{
		Containers.boltPouch().load(parse(
			configManager.getConfiguration(ContainerViewerConfig.GROUP, BOLT_SLOTS_KEY)));
	}

	private void saveBoltSlots()
	{
		configManager.setConfiguration(ContainerViewerConfig.GROUP, BOLT_SLOTS_KEY,
			serialize(Containers.boltPouch().learned()));
	}

	private void loadContents()
	{
		contents.clear();
		for (Container container : Containers.ALL)
		{
			if (container.source == Container.Source.VARBITS)
			{
				continue;
			}

			Map<Integer, Integer> stored = parse(
				configManager.getRSProfileConfiguration(ContainerViewerConfig.GROUP, STORAGE_PREFIX + container.key));
			if (stored != null)
			{
				contents.put(container.key, stored);
			}
		}
		overlay.invalidate();
	}

	private void saveContents(Container container)
	{
		Map<Integer, Integer> held = contents.get(container.key);
		if (held == null)
		{
			return;
		}

		configManager.setRSProfileConfiguration(ContainerViewerConfig.GROUP,
			STORAGE_PREFIX + container.key, serialize(held));
	}

	private static String serialize(Map<Integer, Integer> items)
	{
		StringBuilder sb = new StringBuilder();
		for (Map.Entry<Integer, Integer> entry : items.entrySet())
		{
			if (sb.length() > 0)
			{
				sb.append(',');
			}
			sb.append(entry.getKey()).append(':').append(entry.getValue());
		}
		return sb.toString();
	}

	private static Map<Integer, Integer> parse(String value)
	{
		if (value == null)
		{
			return null;
		}

		Map<Integer, Integer> items = new LinkedHashMap<>();
		for (String entry : value.split(","))
		{
			String[] parts = entry.split(":");
			if (parts.length != 2)
			{
				continue;
			}

			try
			{
				int item = Integer.parseInt(parts[0]);
				int quantity = Integer.parseInt(parts[1]);
				if (item > 0 && quantity > 0)
				{
					items.merge(item, quantity, Integer::sum);
				}
			}
			catch (NumberFormatException e)
			{
				log.debug("Skipping malformed stored entry {}", entry);
			}
		}
		return Collections.unmodifiableMap(items);
	}

	private static final class PendingPickup
	{
		final Container container;
		final int itemId;
		final WorldPoint location;
		final int clickTick;
		final int inventoryBefore;
		int quantity;
		int despawnTick = -1;

		PendingPickup(Container container, int itemId, WorldPoint location, int clickTick, int inventoryBefore)
		{
			this.container = container;
			this.itemId = itemId;
			this.location = location;
			this.clickTick = clickTick;
			this.inventoryBefore = inventoryBefore;
		}
	}

	@Provides
	ContainerViewerConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(ContainerViewerConfig.class);
	}
}
