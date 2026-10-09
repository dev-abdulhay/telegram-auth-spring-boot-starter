package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBot;

import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Captures outgoing bot messages instead of calling Telegram. */
class RecordingBot extends TelegramBot {

    record Sent(long chatId, String text, String markup) { }

    final List<Sent> sent = new CopyOnWriteArrayList<>();

    RecordingBot() {
        super(HttpClient.newHttpClient(), "x");
    }

    @Override public void sendMessage(long chatId, String text) { sendMessage(chatId, text, null); }
    @Override public void sendMessage(long chatId, String text, String markup) { sent.add(new Sent(chatId, text, markup)); }
    @Override public void answerCallbackQuery(String id, String text) { }
    @Override public void editMessageText(long chatId, long messageId, String text) { }
}
