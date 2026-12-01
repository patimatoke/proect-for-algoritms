package com.artsfera.service;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Small dependency-free SMTP client for verification messages (STARTTLS or implicit TLS). */
final class SmtpMailSender {
    private static final int TIMEOUT_MILLIS = 12_000;

    private SmtpMailSender() {}

    static void sendVerification(String host, int port, boolean implicitTls, boolean startTls,
                                 String username, String password, String from,
                                 String recipient, String name, String code) throws IOException {
        Socket socket = null;
        try {
            if (implicitTls) {
                SSLSocketFactory sslFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                socket = sslFactory.createSocket();
                socket.connect(new InetSocketAddress(host, port), TIMEOUT_MILLIS);
                socket.setSoTimeout(TIMEOUT_MILLIS);
                ((SSLSocket) socket).startHandshake();
            } else {
                socket = new Socket();
                socket.connect(new InetSocketAddress(host, port), TIMEOUT_MILLIS);
                socket.setSoTimeout(TIMEOUT_MILLIS);
            }

            Session session = new Session(socket);
            session.expect(220);
            session.command("EHLO artsfera.local", 250);

            if (!implicitTls && startTls) {
                session.command("STARTTLS", 220);
                SSLSocket tlsSocket = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(socket, host, port, true);
                tlsSocket.setSoTimeout(TIMEOUT_MILLIS);
                tlsSocket.startHandshake();
                socket = tlsSocket;
                session = new Session(socket);
                session.command("EHLO artsfera.local", 250);
            }

            if (username != null && !username.isBlank()) {
                if (password == null || password.isBlank()) {
                    throw new IOException("SMTP_PASSWORD обязателен при SMTP_USERNAME");
                }
                session.command("AUTH LOGIN", 334);
                session.command(Base64.getEncoder().encodeToString(username.getBytes(StandardCharsets.UTF_8)), 334);
                session.command(Base64.getEncoder().encodeToString(password.getBytes(StandardCharsets.UTF_8)), 235);
            }

            String safeFrom = cleanHeader(from);
            String safeRecipient = cleanHeader(recipient);
            session.command("MAIL FROM:<" + safeFrom + ">", 250);
            session.command("RCPT TO:<" + safeRecipient + ">", 250, 251);
            session.command("DATA", 354);

            String subject = "=?UTF-8?B?" + Base64.getEncoder().encodeToString(
                    "Код подтверждения ArtСфера".getBytes(StandardCharsets.UTF_8)) + "?=";
            String greeting = "Здравствуйте, " + (name == null ? "" : name.replaceAll("[\\r\\n]", " ")) + "!";
            String text = greeting + "\r\n\r\nВаш код подтверждения ArtСфера: " + code
                    + "\r\nКод действует 15 минут. Если вы не регистрировались, проигнорируйте это письмо.\r\n";
            String encodedBody = Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII))
                    .encodeToString(text.getBytes(StandardCharsets.UTF_8));
            String message = "From: " + safeFrom + "\r\n"
                    + "To: " + safeRecipient + "\r\n"
                    + "Subject: " + subject + "\r\n"
                    + "MIME-Version: 1.0\r\n"
                    + "Content-Type: text/plain; charset=UTF-8\r\n"
                    + "Content-Transfer-Encoding: base64\r\n\r\n"
                    + encodedBody.replace("\r\n.", "\r\n..") + "\r\n.\r\n";
            session.writeRaw(message);
            session.expect(250);
            session.command("QUIT", 221);
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static String cleanHeader(String value) throws IOException {
        if (value == null || value.isBlank() || value.contains("\r") || value.contains("\n")
                || value.contains("<") || value.contains(">")) {
            throw new IOException("Некорректная настройка SMTP адреса отправителя/получателя");
        }
        return value.trim();
    }

    private static final class Session {
        private final BufferedReader reader;
        private final BufferedWriter writer;

        private Session(Socket socket) throws IOException {
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
        }

        private void command(String command, int expected) throws IOException {
            command(command, expected, -1);
        }

        private void command(String command, int expected, int alternative) throws IOException {
            writer.write(command);
            writer.write("\r\n");
            writer.flush();
            expect(expected, alternative);
        }

        private void writeRaw(String message) throws IOException {
            writer.write(message);
            writer.flush();
        }

        private void expect(int expected) throws IOException {
            expect(expected, -1);
        }

        private void expect(int expected, int alternative) throws IOException {
            String line;
            int code = -1;
            StringBuilder response = new StringBuilder();
            do {
                line = reader.readLine();
                if (line == null) throw new IOException("SMTP сервер закрыл соединение");
                response.append(line).append(' ');
                if (line.length() >= 3 && Character.isDigit(line.charAt(0))) {
                    code = Integer.parseInt(line.substring(0, 3));
                }
            } while (line.length() > 3 && line.charAt(3) == '-');
            if (code != expected && code != alternative) {
                // Не включаем содержимое AUTH-ответов/паролей в сообщение ошибки.
                throw new IOException("SMTP вернул код " + code + " при ожидании " + expected);
            }
        }
    }
}
