# omeringer

Native Android Messenger-like chat app by Omar Faruque. No WebView.

- Package: `com.omar.omeringer`
- Offline-first: SQLite outbox, auto-sync to Supabase when internet returns
- Email/password auth via Supabase, chats, reactions, typing, seen
- Voice/video calling: not included yet

## Build
Requires Android SDK build-tools. Set `KEYSTORE_PASS` env var for signing, then run `./build.sh`.
