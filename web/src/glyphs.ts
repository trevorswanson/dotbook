// Made by design/build.mjs from design/tokens.json. Change it there.
export const glyphs = {
  "task": {
    "fill": "M12 8.4a3.6 3.6 0 1 0 0 7.2a3.6 3.6 0 1 0 0-7.2z"
  },
  "event": {
    "stroke": "M12 6.8a5.2 5.2 0 1 0 0 10.4a5.2 5.2 0 1 0 0-10.4z"
  },
  "note": {
    "stroke": "M6.5 12h11"
  },
  "done": {
    "stroke": "M7 7l10 10M17 7L7 17"
  },
  "migrated": {
    "stroke": "M8.5 6l7 6l-7 6"
  },
  "scheduled": {
    "stroke": "M15.5 6l-7 6l7 6"
  },
  "star": {
    "stroke": "M12 6v12M6.8 9l10.4 6M17.2 9L6.8 15"
  },
  "idea": {
    "stroke": "M12 5.5v8M12 18v.1"
  }
} as const
export type GlyphName = keyof typeof glyphs
/** For buttons, not for bullets. Drawn like the glyphs, as lines. */
export const icons = {
  "back": "M14.5 6l-6 6l6 6",
  "next": "M9.5 6l6 6l-6 6",
  "calendar": "M5 7h14v12H5zM5 11h14M9 4.5V8M15 4.5V8",
  "open": "M8 10l4 4l4-4",
  "add": "M12 6v12M6 12h12",
  "close": "M7 7l10 10M17 7L7 17",
  "edit": "M5 19l1-4L15.5 5.5l3 3L9 18zM13.5 7.5l3 3",
  "today": "M6 4.5h12v15H6zM9.5 9h5M9.5 12.5h5",
  "month": "M5 6h14v13H5zM5 10h14M9 4v3M15 4v3",
  "future": "M5 12h13M13 7l5 5l-5 5",
  "collections": "M5 7h14M5 12h14M5 17h9",
  "review": "M19 12a7 7 0 1 1-2.2-5.1M19 4.5v3.5h-3.5",
  "settings": "M5 8h7M16 8h3M12 8a2 2 0 1 0 4 0a2 2 0 1 0-4 0M5 16h3M12 16h7M8 16a2 2 0 1 0 4 0a2 2 0 1 0-4 0"
} as const
export type IconName = keyof typeof icons
export const pageColor = { light: '#F6F7F9', dark: '#12161D' }
