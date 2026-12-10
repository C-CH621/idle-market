package cn.edu.idle.trade.market;

import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/trade/chat")
class ChatController {
    private final ChatService chat;
    ChatController(ChatService chat) { this.chat = chat; }

    record OpenRequest(String listingId) {}
    record ReadRequest(long lastSeen) {}

    @PostMapping("/conversations")
    ChatService.Conversation open(@AuthenticationPrincipal Jwt user, @RequestBody OpenRequest request) {
        return chat.open(user.getSubject(), request.listingId());
    }

    @GetMapping("/conversations")
    List<ChatService.Conversation> inbox(@AuthenticationPrincipal Jwt user, @RequestParam(defaultValue = "0") int offset) {
        return chat.inbox(user.getSubject(), offset);
    }

    @GetMapping("/unread")
    ResponseEntity<Map<String, Boolean>> unread(@AuthenticationPrincipal Jwt user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("unread", chat.hasUnread(user.getSubject())));
    }

    @GetMapping("/conversations/{id}/messages")
    List<ChatService.Message> history(@AuthenticationPrincipal Jwt user, @PathVariable String id,
                                      @RequestParam(required = false) Long before) {
        return chat.history(id, user.getSubject(), before);
    }

    @PostMapping("/conversations/{id}/messages")
    ChatService.Message send(@AuthenticationPrincipal Jwt user, @PathVariable String id, @RequestBody ChatService.SendRequest request) {
        return chat.send(id, user.getSubject(), request);
    }

    @PostMapping("/conversations/{id}/read")
    ResponseEntity<Void> read(@AuthenticationPrincipal Jwt user, @PathVariable String id, @RequestBody ReadRequest request) {
        chat.markRead(id, user.getSubject(), request.lastSeen());
        return ResponseEntity.noContent().build();
    }

    @GetMapping(value = "/conversations/{id}/photos/{messageId}", produces = MediaType.IMAGE_JPEG_VALUE)
    ResponseEntity<byte[]> photo(@AuthenticationPrincipal Jwt user, @PathVariable String id, @PathVariable long messageId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
            .body(chat.photo(id, user.getSubject(), messageId));
    }
}
