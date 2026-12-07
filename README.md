# Container Viewer
Shows the contents of a container as icons when you hover over it, for every container in the game,
with a setting to turn each one on or off.

Containers:
- Looting bag, seed box, tackle box, forestry kit, huntsman's kit, Dizana's quiver, barbarian knapsack
- Rune pouch (divine included), plank sack, bolt pouch
- Herb sack (silklined included), gem bag, coal bag, fish barrel (fish sack barrel included),
  log basket, forestry basket, flamtaer bag, gem pouch and gem sack, essence pouches (small to
  colossal), hunter guild meat pouch and fur pouch, forager's pouch,
  Mastering Mixology reagent pouch

The druid pouch is left out, since it holds charges rather than items.

How much the client knows depends on the container:
- The rune pouch and the plank sack are kept in varbits, so those are always exact.
- The bolt pouch keeps an exact count per slot in varbits, but the client is never told which bolt a
  slot holds, only a number of the game's own. Those numbers are learned from the pouch interface
  the first time it is opened and then remembered, for every character, so after opening it once the
  pouch is exact as well. Until then the hover asks you to open it.
- The looting bag, seed box, tackle box, forestry kit, huntsman's kit, quiver and knapsack are sent
  to the client in full, so those are exact once the container has been opened once.
- The looting bag is only sent when it is checked, not when items are put in it, so after the first
  check it is kept up to date from the inventory: items stored through its deposit screen, items used
  on it, and items picked up into it while it is open. Each check sets it back to the exact contents.
- The rest are only listed in the chat when checked. Check one to load it, and it is then kept up to
  date from the inventory as you fill it, empty it and pick things up with it open. Items that go in
  without passing through the inventory, such as herbs harvested straight into an open herb sack, are
  not counted until the next check.

Config options:
- Show above other tooltips
- Show how full it is
- Show total value
- Show high alch value
- Sort by value
- Stack identical items
- Text color
- One toggle per container
