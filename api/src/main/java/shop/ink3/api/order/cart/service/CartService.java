package shop.ink3.api.order.cart.service;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.extern.slf4j.Slf4j;
import shop.ink3.api.book.book.entity.Book;
import shop.ink3.api.book.book.exception.BookNotFoundException;
import shop.ink3.api.book.book.repository.BookRepository;
import shop.ink3.api.common.uploader.MinioService;
import shop.ink3.api.coupon.store.dto.CouponStoreDto;
import shop.ink3.api.coupon.store.service.CouponStoreService;
import shop.ink3.api.order.cart.dto.CartCouponResponse;
import shop.ink3.api.order.cart.dto.CartRequest;
import shop.ink3.api.order.cart.dto.CartResponse;
import shop.ink3.api.order.cart.dto.CartUpdateRequest;
import shop.ink3.api.order.cart.entity.Cart;
import shop.ink3.api.order.cart.event.CartChangedEvent;
import shop.ink3.api.order.cart.repository.CartRepository;
import shop.ink3.api.order.common.exception.CartNotFoundException;
import shop.ink3.api.user.user.entity.User;
import shop.ink3.api.user.user.exception.UserNotFoundException;
import shop.ink3.api.user.user.repository.UserRepository;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class CartService {
    public static final String CART_KEY_PREFIX = "cart:user:";

    private final RedisTemplate<String, Object> redisTemplate;
    private final MinioService minioService;

    private final CouponStoreService couponStoreService;
    private final UserRepository userRepository;
    private final BookRepository bookRepository;
    private final CartRepository cartRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${minio.book-bucket}")
    private String bucket;

    public CartResponse addCartItem(CartRequest request) {
        User user = userRepository.findById(request.userId())
                .orElseThrow(() -> new UserNotFoundException(request.userId()));
        Book book = bookRepository.findById(request.bookId())
                .orElseThrow(() -> new BookNotFoundException(request.bookId()));

        Cart cart = cartRepository.findByUserIdAndBookId(user.getId(), book.getId());

        if (Objects.nonNull(cart)) {
            cart.updateQuantity(cart.getQuantity() + request.quantity());
        } else {
            cart = Cart.builder()
                    .user(user)
                    .book(book)
                    .quantity(request.quantity())
                    .build();
        }
        Cart savedCart = cartRepository.save(cart);
        CartResponse response = CartResponse.from(savedCart, getThumbnailUrl(savedCart.getBook()));
        eventPublisher.publishEvent(new CartChangedEvent(savedCart.getUser().getId()));

        return response;
    }

    public CartResponse updateCartQuantity(Long cartId, CartUpdateRequest request) {
        Cart cart = cartRepository.findById(cartId).orElseThrow(() -> new CartNotFoundException(cartId));

        cart.updateQuantity(request.quantity());
        cartRepository.save(cart);

        CartResponse response = CartResponse.from(cart, getThumbnailUrl(cart.getBook()));
        eventPublisher.publishEvent(new CartChangedEvent(cart.getUser().getId()));

        return response;
    }

    @Transactional(readOnly = true)
    public List<CartResponse> getCartItemsByUserId(Long userId) {
        List<Cart> carts = cartRepository.findByUserId(userId);
        return carts.stream()
            .map(cart -> {
                String presignedUrl = getThumbnailUrl(cart.getBook());
                return CartResponse.from(cart, presignedUrl);
            })
            .toList();
    }

    @Transactional(readOnly = true)
    public List<CartCouponResponse> getCartItemsWithCoupons(Long userId) {
        List<Cart> carts = cartRepository.findByUserId(userId);
        return carts.stream()
            .map(cart -> {
                String presignedUrl = getThumbnailUrl(cart.getBook());
                List<CouponStoreDto> coupons = couponStoreService.getApplicableCouponStores(userId, cart.getBook().getId());
                return CartCouponResponse.from(cart, coupons, presignedUrl);
            })
            .toList();
    }

    @Transactional(readOnly = true)
    public List<CartCouponResponse> getSelectCartsWithCoupon(Long userId, List<Long> cartIds) {
        List<Cart> carts = cartRepository.findAllByUserIdAndIdIn(userId, cartIds);
        return carts.stream()
            .map(cart -> {
                String presignedUrl = getThumbnailUrl(cart.getBook());
                List<CouponStoreDto> coupons = couponStoreService.getApplicableCouponStores(userId, cart.getBook().getId());
                return CartCouponResponse.from(cart, coupons, presignedUrl);
            })
            .toList();
    }

    // @Transactional(readOnly = true)
    // public List<CartResponse> getCartItems(Long userId) {
    //     List<Cart> carts = cartRepository.findByUserId(userId);
    //     return carts.stream()
    //         .map(cart -> {
    //             String presignedUrl = getThumbnailUrl(cart.getBook());
    //             return CartResponse.from(cart, presignedUrl);
    //         })
    //         .toList();
    // }

    @Transactional(readOnly = true)
    public List<CartResponse> getCartItems(Long userId) {
        String key = CART_KEY_PREFIX + userId;
        HashOperations<String, String, CartResponse> ops = hashOps();

        if (redisTemplate.hasKey(key)) {
            log.info("[CACHE-HIT] userId={}", userId);
            return ops.entries(key).values().stream().toList();
        }

        log.info("[CACHE-MISS] userId={}", userId);

        List<Cart> carts = cartRepository.findByUserId(userId);
        List<CartResponse> responses = carts.stream()
            .map(cart -> {
                String presignedUrl = getThumbnailUrl(cart.getBook());
                return CartResponse.from(cart, presignedUrl);
            })
            .toList();

        cacheCarts(key, responses);

        return responses;
    }

    public void deleteCartItems(Long userId) {
        if (!userRepository.existsById(userId)) {
            throw new UserNotFoundException(userId);
        }

        cartRepository.deleteAllByUserId(userId);
        eventPublisher.publishEvent(new CartChangedEvent(userId));
    }

    public void deleteCartItem(Long cartId) {
        Cart cart = cartRepository.findById(cartId).orElseThrow(() -> new CartNotFoundException(cartId));

        cartRepository.deleteById(cartId);

        eventPublisher.publishEvent(new CartChangedEvent(cart.getUser().getId()));
    }

    private HashOperations<String, String, CartResponse> hashOps() {
        return redisTemplate.opsForHash();
    }

    // 캐시는 조회 시에만, 장바구니 전체를 한 번에 적재한다.
    private void cacheCarts(String key, List<CartResponse> responses) {
        if (responses.isEmpty()) {
            return;
        }
        hashOps().putAll(key, responses.stream()
            .collect(Collectors.toMap(response -> response.id().toString(), Function.identity())));
        redisTemplate.expire(key, Duration.ofDays(3));
    }

    private String getThumbnailUrl(Book book) {
        return book.getThumbnailUrl().startsWith("https") ? book.getThumbnailUrl()
            : minioService.getPresignedUrl(book.getThumbnailUrl(), bucket);
    }
}
