# Second-screen panel

Dual-screen Android handhelds (for example the AYN Thor) have a second display. While the game
runs on the main display, the app can show a touch panel on the second one. The panel reads the
game's state and shows it. It never changes the game.

On a device with only one display, nothing starts: no window, no display listener and no
polling. The game runs exactly as before.

## What the panel shows

The header shows the current place: country and kind (town, entrance, day or night act,
mission, boss), worked out from the game's internal stage id, plus day or night and the stage
time. Below the header are five tabs:

| Tab | Content |
| --- | --- |
| MAP | A schematic map of the current place with a "you are here" marker. This only works with map files the player supplies (see below). Without a map file, the tab shows the location card "No map for this area yet". |
| ITEMS | The occupied item slots of the save data with their counts, listed by slot number ("Item 12"). The app ships no item names or categories. The list is shown only while the game's item table in memory has the expected number of entries. Otherwise the tab shows only the number of kinds owned and offers the Finder. |
| STATS | Rings, Sun and Moon Medals, experience, the level of each skill and lives. In a stage it also shows the stage rings, scores, rank targets and a projected result rank. |
| RECORDS | The stage records of the save data, grouped by country: best score, best time, best rank, and medals found against the per-stage medal totals. Each row is labelled with the country, the kind of stage and its record key (for example "Apotos Day Act 1  #60090"). The app ships no stage or mission titles. |
| FIND | The Finder: a manual search of the game's memory for a value the player can see on screen (for example a ring count). It is used for values the panel cannot read by itself. Results are kept in the app's own files directory. |

Each value is shown only after two good readings in a row. Each pointer is checked before it is
followed. A value that fails a check is shown as a dash and does not hide the other values.

## Device testing status

So far these have been tested on a single device (AYN Thor) running this version of the game.

Proven on the device:

- the panel window on the second display, and touch input on it;
- the stage id, day or night, the loading flag and the stage time;
- the enemy score in a stage;
- the save-data gate (the checks that decide whether the save block can be trusted);
- the ring total, the Sun and Moon Medal totals and their levels, and the town layout of the
  STATS tab;
- the experience value, the skill level values and lives on an early save (lives matched the
  game's own display).

Worked out from the game code but not yet tested on a device:

- which skill each level belongs to (the skill names);
- the item-table size check and the ITEMS list;
- the RECORDS tab (per-stage records against the medal totals);
- the rank targets and the projected result rank;
- the trick, time, ring and speed bonuses;
- the night values (Werehog rings, combo and crush scores);
- the player position chain behind the map marker.
Until these have been compared against the game's own screens, treat them as expected to
work, not as proven.

## Supplying map files

The app contains no map data. The MAP tab looks for files the player makes themselves from
their own copy of the game, in the app's external files directory:

    Android/data/<application id>/files/maps/<stage id>.json

`<stage id>` is the game's internal stage id, as shown in the panel's log (for example
`Town_Mykonos`). At night, a town uses `<stage id>_Night.json` if that file exists. The folder is
read once when the panel starts, so restart the app after adding files. A file larger than
512 KB, a file that does not parse, or a file whose `id` does not match its name is ignored, and
the place shows the location card.

A map file is a JSON object. Every coordinate is a game world unit on the X/Z plane, with +X to
the right and +Z down the screen:

| Field | Meaning |
| --- | --- |
| `v` | Format version, must be `1` |
| `id` | The stage id; must equal the file name |
| `kind` | `"town"`, `"entrance"` or anything else for an act |
| `grp` | `"A"`: the ground has been checked against the spawn point and objects. `"B"`: picture only. `"C"`: no trusted ground; lines and objects only, and no marker is drawn |
| `b`, `f` | Required boxes `[minX, minZ, maxX, maxZ]`: everything, and the area to fit first |
| `yr` | Optional `[lowY, highY]` |
| `spawn` | Optional `[x, y, z, yawDegrees]` |
| `ground`, `water`, `walk` | Lists of closed rings `[x0, z0, x1, z1, ...]` |
| `guide`, `lines` | Lists of open polylines `[x0, z0, ...]` |
| `exit` | Flat list of `x, z, code` triples (0 none, 1 world map, 2 entrance, 3 town) |
| `door`, `sign`, `hour`, `npc`, `goal`, `check` | Flat lists of `x, z` pairs |

A file that has no `ground`, no `walk` and fewer than 8 line points counts as having no map.

## Safety

- **Read-only.** Guest memory is read through `/proc/self/mem`, opened read-only, and only
  after the address has been checked against `/proc/self/maps`. The memory reader never writes to
  game memory and makes no native calls. The only call into the game is the forwarding of
  controller and key events that reach the panel window, through SDL's existing input path.
  The panel changes no game state.
- **One background thread.** Every read happens on one low-priority thread. Any unexpected
  error turns live data off, and the game is left alone.
- **No panel without a second display.** Polling runs only while a second display is there to
  show the panel. It stops when the game goes to the background.
- **Debug-only memory dumps.** `GuestDump` writes a memory dump when a `dump.request` file
  appears in the app's files directory. It is compiled into every build but runs only in
  debuggable builds (`ApplicationInfo.FLAG_DEBUGGABLE`, checked at run time). In a release build
  it never looks for or writes any file.
- **No game data in the app.** The app ships no map data, item names or stage and mission
  titles. Item slots and stage records are shown by number and by labels worked out from ids.
