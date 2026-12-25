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
export const pageColor = { light: '#F6F7F9', dark: '#12161D' }
