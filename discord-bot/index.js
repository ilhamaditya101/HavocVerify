require("dotenv").config();
const { Client, GatewayIntentBits, Partials } = require("discord.js");

const required = ["DISCORD_TOKEN", "VERIFY_CHANNEL_ID", "API_URL", "API_SECRET"];
for (const key of required) {
  if (!process.env[key]) {
    console.error(`Missing environment variable: ${key}`);
    process.exit(1);
  }
}

const client = new Client({
  intents: [GatewayIntentBits.Guilds, GatewayIntentBits.GuildMessages, GatewayIntentBits.MessageContent],
  partials: [Partials.Channel]
});

const cooldown = new Map();

client.once("ready", () => {
  console.log(`Havoc Verify online as ${client.user.tag}`);
});

client.on("messageCreate", async (message) => {
  if (message.author.bot || message.guildId === null) return;
  if (message.channelId !== process.env.VERIFY_CHANNEL_ID) return;

  const code = message.content.trim();
  if (!/^[0-9]{4,8}$/.test(code)) {
    await message.reply("Format kode tidak valid. Kirim kode angka dari layar Minecraft saja.");
    return;
  }

  const now = Date.now();
  const last = cooldown.get(message.author.id) || 0;
  if (now - last < 3000) {
    await message.reply("Tunggu sebentar sebelum mencoba lagi.");
    return;
  }
  cooldown.set(message.author.id, now);

  try {
    const response = await fetch(process.env.API_URL, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "Authorization": `Bearer ${process.env.API_SECRET}`
      },
      body: JSON.stringify({ code, discordId: message.author.id }),
      signal: AbortSignal.timeout(8000)
    });

    const result = await response.json().catch(() => ({}));
    if (response.ok && result.ok) {
      await message.reply(`✅ Verifikasi berhasil! Akun Minecraft **${result.player}** sudah terhubung dengan Discord kamu. Sekarang coba masuk kembali ke server Havoc.`);
    } else if (response.status === 404) {
      await message.reply("❌ Kode tidak ditemukan atau sudah kedaluwarsa. Coba masuk kembali ke Minecraft untuk mendapatkan kode baru.");
    } else if (response.status === 409) {
      await message.reply("❌ Akun Discord ini sudah terhubung dengan akun Minecraft lain.");
    } else {
      await message.reply("⚠️ Sistem verifikasi sedang mengalami kendala. Coba lagi nanti atau hubungi staff.");
      console.error("API error:", response.status, result);
    }
  } catch (error) {
    console.error("Could not contact Paper API:", error);
    await message.reply("⚠️ Server verifikasi sedang tidak bisa dihubungi. Hubungi staff Havoc.");
  }
});

client.login(process.env.DISCORD_TOKEN);
