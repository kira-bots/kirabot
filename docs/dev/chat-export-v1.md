# Chat export format (`kira-chat-export-v1`, T-R1-CORE-04)

Owner: Gemini 4 Neon. Date: 2026-11-28 (Africa/Cairo). Status: implemented in `domain/conversations`.

Kira exports individual conversations on user request in two plaintext formats (a warning is shown in the UI before saving, because exports leave the encrypted store):

1. **JSON (`kira-chat-export-v1`)**: structured representation containing `schema`, `exportedAtEpochMillis`, `spaceId`, `chatId`, `title`, `createdAt`, `updatedAt`, and ordered `messages` with their ordered `parts` (`index`, `kind`, `body`, `ref`).
2. **Markdown (`.md`)**: `# <title>` followed by `## User` / `## Assistant` sections and quoted non-text parts (`citation`, `reasoning_summary`, `attachment`, etc.).
