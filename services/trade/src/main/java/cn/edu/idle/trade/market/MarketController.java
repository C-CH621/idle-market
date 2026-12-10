package cn.edu.idle.trade.market;

import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.http.CacheControl;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/trade")
public class MarketController {
    private final MarketService service;
    public MarketController(MarketService service) { this.service = service; }

    @PostMapping("/listings")
    ResponseEntity<?> publish(@AuthenticationPrincipal Jwt jwt, @RequestBody MarketService.PublishRequest request) {
        var validation = service.validate(request);
        if (!validation.valid()) return ResponseEntity.unprocessableEntity().body(validation);
        var id = service.publish(jwt.getSubject(), request);
        return ResponseEntity.created(URI.create("/api/trade/listings/" + id)).body(Map.of("listingId", id, "status", "ON_SALE"));
    }
    @GetMapping("/listings")
    Object search(@RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "") String keyword,
                  @RequestParam(defaultValue = "20") int limit, @RequestParam(defaultValue = "0") int offset) {
        return Map.of("items", service.search(category, keyword, limit, offset),
            "total", service.countSearch(category, keyword), "limit", limit, "offset", offset);
    }
    @GetMapping("/listings/{id}")
    Object detail(@PathVariable String id) { return service.detail(id); }

    @GetMapping("/my-listings")
    ResponseEntity<MarketService.ListingPage> myListings(@AuthenticationPrincipal Jwt user, @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "20") int limit, @RequestParam(defaultValue = "0") int offset) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.myListings(user.getSubject(), status, limit, offset));
    }

    @GetMapping("/wishlist")
    ResponseEntity<MarketService.ListingPage> wishlist(@AuthenticationPrincipal Jwt user,
            @RequestParam(defaultValue = "20") int limit, @RequestParam(defaultValue = "0") int offset) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.wishlist(user.getSubject(), limit, offset));
    }

    @GetMapping("/wishlist/status")
    ResponseEntity<List<String>> savedListingIds(@AuthenticationPrincipal Jwt user, @RequestParam(required = false) List<String> ids) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.savedListingIds(user.getSubject(), ids));
    }

    @PutMapping("/wishlist/{id}")
    ResponseEntity<Void> saveListing(@AuthenticationPrincipal Jwt user, @PathVariable String id) {
        service.saveListing(user.getSubject(), id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/wishlist/{id}")
    ResponseEntity<Void> removeSavedListing(@AuthenticationPrincipal Jwt user, @PathVariable String id) {
        service.removeSavedListing(user.getSubject(), id);
        return ResponseEntity.noContent().build();
    }
    @PatchMapping("/listings/{id}")
    Object edit(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody MarketService.EditListing request) {
        return service.edit(jwt.getSubject(), id, request);
    }
    @PostMapping("/listings/{id}/withdraw")
    Object withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return service.withdraw(jwt.getSubject(), id);
    }

    @GetMapping(value = "/photos/{id}/{slot}", produces = MediaType.IMAGE_JPEG_VALUE)
    ResponseEntity<byte[]> photo(@PathVariable String id, @PathVariable int slot) {
        return ResponseEntity.ok().cacheControl(CacheControl.noCache()).contentType(MediaType.IMAGE_JPEG).body(service.photo(id, slot));
    }

    @PostMapping("/orders/{id}/meetup")
    Object propose(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody MarketService.MeetupRequest request) {
        return service.arrange(jwt.getSubject(), id, request, false);
    }
    @PostMapping("/orders/{id}/meetup/accept")
    Object accept(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody MarketService.MeetupRequest request) {
        return service.arrange(jwt.getSubject(), id, request, true);
    }

    public record OrderRequest(String listingId, Long expectedPriceFen) {}
    @PostMapping("/orders")
    ResponseEntity<?> place(@AuthenticationPrincipal Jwt jwt, @RequestBody OrderRequest request,
                            @RequestHeader("Idempotency-Key") String key) {
        var result = service.place(jwt.getSubject(), request.listingId(), key, request.expectedPriceFen());
        return ResponseEntity.status(result.created() ? 201 : 200).body(result.order());
    }
    @GetMapping("/orders")
    Object orders(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "20") int limit, @RequestParam(defaultValue = "0") int offset) {
        return Map.of("items", service.myOrders(jwt.getSubject(), limit, offset), "limit", limit, "offset", offset);
    }
    @PostMapping("/orders/{id}/complete")
    Object complete(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) { return service.transition(jwt.getSubject(), id, true); }
    @PostMapping("/orders/{id}/cancel")
    Object cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) { return service.transition(jwt.getSubject(), id, false); }
}
