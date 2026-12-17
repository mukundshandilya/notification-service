package com.notification.service;

import com.notification.dto.NotificationRequest;
import com.notification.model.NotificationChannel;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
public class NotificationRequestHasher {

    public String hash(NotificationRequest request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            NotificationChannel channel = request.getChannel() == null
                    ? NotificationChannel.EMAIL : request.getChannel();

            updateField(digest, channel.name());
            updateField(digest, request.getRecipient().trim());
            updateField(digest, request.getMessage());

            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void updateField(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }
}
