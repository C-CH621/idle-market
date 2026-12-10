package cn.edu.idle.common;

import java.util.List;

public final class ChatModeration {
    private ChatModeration() {}

    public static final int MAX_TEXT = 1200;
    public static final int MAX_PHOTO = 327_680;

    public record Request(String text, String jpeg, List<String> recentTexts) {}
    public record Result(Decision decision) {}

    public enum Decision {
        ALLOW, CONTACT, PAYMENT, OFF_PLATFORM, UNSURE
    }
}
