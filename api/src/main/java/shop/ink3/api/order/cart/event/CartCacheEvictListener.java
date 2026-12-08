package shop.ink3.api.order.cart.event;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import shop.ink3.api.book.book.event.BookUpdatedEvent;
import shop.ink3.api.order.cart.repository.CartRepository;
import shop.ink3.api.order.cart.service.CartService;

/** DB 커밋 이후에 장바구니 캐시를 삭제한다. 다음 조회에서 DB 기준으로 전체를 다시 적재한다. */
@RequiredArgsConstructor
@Component
public class CartCacheEvictListener {
    private final RedisTemplate<String, Object> redisTemplate;
    private final CartRepository cartRepository;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCartChanged(CartChangedEvent event) {
        redisTemplate.delete(CartService.CART_KEY_PREFIX + event.userId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBookUpdated(BookUpdatedEvent event) {
        List<String> keys = cartRepository.findUserIdsByBookId(event.bookId()).stream()
                .map(userId -> CartService.CART_KEY_PREFIX + userId)
                .toList();
        if (!keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }
}
