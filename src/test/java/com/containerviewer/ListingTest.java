package com.containerviewer;

import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * The wording of every listing the plugin has to read, so that a change to the reading can be tried
 * against all of them at once.
 */
public class ListingTest
{
	private static final Map<String, Integer> ITEMS = items();

	private static final Listing.Names NAMES = name -> {
		Integer item = ITEMS.get(name.toLowerCase());
		return item != null ? item : -1;
	};

	private static Map<String, Integer> items()
	{
		Map<String, Integer> items = new HashMap<>();
		items.put("grimy guam leaf", 199);
		items.put("grimy marrentill", 201);
		items.put("uncut sapphire", 1623);
		items.put("pure essence", 7936);
		items.put("rune essence", 1436);
		items.put("logs", 1511);
		items.put("oak logs", 1521);
		items.put("raw shark", 383);
		items.put("limestone brick", 3420);
		items.put("coal", 453);
		items.put("herb sack", 13226);
		items.put("log basket", 28140);
		return items;
	}

	private static int item(String message)
	{
		String[] parts = Listing.parts(Listing.clean(message));
		return Listing.item(parts[parts.length - 1], NAMES);
	}

	@Test
	public void readsACountAndNameLine()
	{
		assertEquals(199, item("7 x Grimy guam leaf"));
		assertEquals(7, Listing.number("7 x Grimy guam leaf"));
	}

	@Test
	public void readsANameAndCountLine()
	{
		assertEquals(1521, item("Oak logs x 12"));
		assertEquals(12, Listing.number("Oak logs x 12"));
		assertEquals(1521, item("Oak logs: 12"));
		assertEquals(12, Listing.number("Oak logs: 12"));
	}

	@Test
	public void readsACountWithoutAnX()
	{
		assertEquals(383, item("5 Raw shark"));
		assertEquals(5, Listing.number("5 Raw shark"));
	}

	@Test
	public void readsAnItemOutOfASentence()
	{
		assertEquals(383, item("You have 5 raw sharks in your fish barrel."));
		assertEquals(5, Listing.number("You have 5 raw sharks in your fish barrel."));
	}

	@Test
	public void readsACountWrittenInWords()
	{
		assertEquals(7936, item("There are twelve pure essence in this pouch."));
		assertEquals(12, Listing.number("There are twelve pure essence in this pouch."));
		assertEquals(1436, item("There is one rune essence in this pouch."));
		assertEquals(1, Listing.number("There is one rune essence in this pouch."));
		assertEquals(27, Listing.number("There are twenty-seven pure essence in this pouch."));
		assertEquals(40, Listing.number("There are forty pure essence in this pouch."));
	}

	@Test
	public void readsTheItemRatherThanTheContainer()
	{
		assertEquals(199, item("You look in your herb sack and see: 7 x Grimy guam leaf"));
		assertEquals(1511, item("Your log basket contains: 5 x Logs"));
	}

	@Test
	public void readsAPlural()
	{
		assertEquals(1623, item("Your gem bag contains 3 uncut sapphires."));
		assertEquals(3, Listing.number("Your gem bag contains 3 uncut sapphires."));
	}

	@Test
	public void readsAThousandsComma()
	{
		assertEquals(1200, Listing.number("1,200 x Grimy marrentill"));
		assertEquals(201, item("1,200 x Grimy marrentill"));
	}

	@Test
	public void splitsOneLineOfSeveralItems()
	{
		String[] parts = Listing.parts("7 x Grimy guam leaf, 1,200 x Grimy marrentill; 2 x Logs");
		assertEquals(3, parts.length);
		assertEquals(199, Listing.item(parts[0], NAMES));
		assertEquals(1200, Listing.number(parts[1]));
		assertEquals(201, Listing.item(parts[1], NAMES));
		assertEquals(1511, Listing.item(parts[2], NAMES));
	}

	@Test
	public void takesTheColouringOut()
	{
		assertEquals(3420, item("<col=ff9040>4 x Limestone brick</col>"));
		assertEquals(4, Listing.number(Listing.clean("<col=ff9040>4 x Limestone brick</col>")));
	}

	@Test
	public void knowsWhenThereIsNothingToList()
	{
		assertTrue(Listing.saysNothing("The herb sack is empty."));
		assertTrue(Listing.saysNothing("Your fish barrel is empty!"));
		assertTrue(Listing.saysNothing("There is no essence in this pouch."));
		assertTrue(Listing.saysNothing("You have no logs in your basket."));
		assertTrue(Listing.saysNothing("Your coal bag contains nothing."));
		assertFalse(Listing.saysNothing("7 x Grimy guam leaf"));
		assertFalse(Listing.saysNothing("There are twelve pure essence in this pouch."));
	}

	@Test
	public void leavesWordingAlone()
	{
		assertEquals(-1, item("You look in your sack and see:"));
		assertEquals(-1, item("It can hold 28 more."));
	}
}
