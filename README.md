# Havoc Verify 1.0.0

Discord verification for Paper 1.21.1. The Paper plugin generates a numeric code and disconnects unverified players. The Discord bot reads messages in one configured channel and submits the code to the plugin's private HTTP API.

## Requirements
- Paper 1.21.1 and Java 21
- Maven 3.9+ to build the plugin
- Node.js 20+ to run the bot
- A Discord application/bot with Message Content Intent enabled

## Build Paper plugin
From `paper-plugin/`:
```bash
mvn package
```
Copy `target/havoc-verify-1.0.0.jar` to the server `plugins/` folder and start the server once.

Edit `plugins/HavocVerify/config.yml`:
- Set `api.token` to a long random secret.
- Keep `api.bind-host` as `127.0.0.1` when bot and Minecraft server share the same network namespace.
- Set disconnect message and code expiry as desired.

Restart the server after changing the API bind address/token. `/havocverify reload` reloads message and expiry config, but does not rebind the HTTP listener.

## Configure Discord bot
1. Create a Discord application at https://discord.com/developers/applications.
2. Add a bot and copy its token.
3. Enable **Message Content Intent** under Bot > Privileged Gateway Intents.
4. Invite it to your Discord server with View Channel, Send Messages, and Read Message History.
5. Enable Developer Mode in Discord, copy the ID of `#verification`.
6. In `discord-bot/`, copy `.env.example` to `.env` and fill in `DISCORD_TOKEN`, `VERIFY_CHANNEL_ID`, `API_URL`, and `API_SECRET` (must exactly match Paper `api.token`).

Install and run:
```bash
npm install
npm start
```

## Same-hosting warning
"Same hosting" works only if the hosting provider allows a Node.js process and the bot can reach the Paper plugin's HTTP listener. On some Minecraft panels, the bot runs in a separate container. In that case `127.0.0.1` will point to the bot container, not the Minecraft container. Ask the host for private container networking or run the bot on a separate trusted host and expose the API only through a private network/VPN. Do not expose the API publicly without firewalling it.

## How it works
- First unverified login attempt creates a code and disconnects the player with the configured message.
- Reconnecting before expiry shows the same code.
- Bot accepts only numeric 4–8 digit messages in the configured channel.
- Paper checks the code and rejects expired/unknown codes.
- Discord IDs can only be linked to one Minecraft UUID.
- Verified UUIDs are stored in `verification.db` and can reconnect.
- `/havocverify unlink <uuid>` removes a link. The player will need to verify again on next join.

## Important limitations
- This starter does not implement a resource pack or custom disconnect-screen layout; the disconnect text is controlled by `disconnect-message`.
- The API uses a shared bearer token. Keep it secret and restrict network access.
- Back up `plugins/HavocVerify/verification.db`.
