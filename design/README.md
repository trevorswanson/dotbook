# Dotbook design system

One source for both apps: `tokens.json`. `node design/build.mjs` writes the CSS variables, the glyph and icon
shapes, the app icon, the drawings for the Today widget and the Kotlin values from it. The build fails if someone edits a
generated file by hand.

**The idea: ink on dot grid.** The page is quiet paper. Bullets are the only ornament, drawn with the same round pen
everywhere. If something isn't a bullet, a word or a thing to press, it probably shouldn't be there.

## Rules for both apps

1. **One accent.** `pen` marks what can be pressed and what migration left behind. `red` is for priority, overdue and
   removing. Nothing else gets a color.
2. **Bullets carry the state.** A finished task gets an X and turns `ink2`. A dropped one is struck through. No
   checkboxes, badges or colored rows.
3. **Glyph first, always in the same column.** Star and idea signs stand to its left, as in the margin on paper.
4. **Three pens.** Capture ends with Task, Event or Note, in that order, each with its glyph. On a phone they come out when
   writing starts, so that the page has the room until then.
5. **Type:** Atkinson Hyperlegible Next, in the five styles in `tokens.json`. Each stands on whole rows of the grid: one for
   everything but a page's title, which takes two. Sentence case everywhere.
6. **The dot grid** is the measure of everything on the page, as in a paper notebook. One step is a line of regular text, so
   it grows and shrinks with the text size, on whole pixels.
   - A line of text stands between two rows of dots. What can be pressed takes two rows, and so does a bullet.
   - The left and right edges of buttons, glyphs and boxes are on a column of dots. The glyph has the first column, and the
     words start at the second. A page is a whole number of steps wide, and the margins share what is left.
   - A habit's box fills one step. Half a step is for centering one row in two. Lines take no room, so that nothing after
     them moves off the grid.
   - Sheets and dialogs are not paper. They have no dots, and take their spacing from `space`.
   - Spacing is a setting. Comfortable gives each bullet, day, habit and collection two rows, with a blank one between the
     words. Compact gives each a single row (`--item`, `Size.item`), and a day's habits two with no gap. What stands alone,
     such as a button or a field, keeps its two rows.
   - With a plain page, the dots go and the layout stays.
7. **Motion:** only the glyph moves, when it is drawn. It is off when the device asks for less motion. On Android the page
   also follows the finger when swiping back. It shrinks into a bottom corner, so that the title and the first lines of the
   page it leads to can be read. In both apps a day follows the finger that turns it.
8. **Settings** is the same button beside every title, or at the foot of the side bar. The state of sync is a dot on it,
   which only shows when something is off. Sync takes a line of its own only when it waits for the person.
9. **Light and dark** follow the device, unless the settings say otherwise. Text has a contrast of at least 4.5 to 1 in both.

10. **Titles** share their line with at most four buttons, each two steps of the grid wide, so a title is one word or a short
   name: "Wednesday", "March", "Week of Mar 1". The rest, such as the date, stands on the line under it.

## Words

The same word for the same thing in both apps, from capture to the message that follows.

| Say | For |
|---|---|
| Task, Event, Note | the three kinds |
| Today, Month, Future, Collections, Review | the five places |
| Move to today, Schedule, Move to a collection | migration |
| Drop | decide against a task (it stays on the page, struck through) |
| Delete | remove a bullet from the journal |
| Star, Idea | the two signs |

The font is under the SIL Open Font License, see `font-license.txt`.
