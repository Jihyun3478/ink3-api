package shop.ink3.api.order.cart.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import shop.ink3.api.book.book.dto.BookUpdateRequest;
import shop.ink3.api.book.book.entity.Book;
import shop.ink3.api.book.book.entity.BookStatus;
import shop.ink3.api.book.book.repository.BookRepository;
import shop.ink3.api.book.book.service.BookService;
import shop.ink3.api.book.category.entity.Category;
import shop.ink3.api.book.category.repository.CategoryRepository;
import shop.ink3.api.book.category.service.CategoryService;
import shop.ink3.api.book.publisher.entity.Publisher;
import shop.ink3.api.book.publisher.repository.PublisherRepository;
import shop.ink3.api.common.config.RedisConfig;
import shop.ink3.api.common.uploader.MinioService;
import shop.ink3.api.coupon.store.service.CouponStoreService;
import shop.ink3.api.elastic.service.BookSearchService;
import shop.ink3.api.order.cart.dto.CartRequest;
import shop.ink3.api.order.cart.dto.CartResponse;
import shop.ink3.api.order.cart.dto.CartUpdateRequest;
import shop.ink3.api.order.cart.event.CartCacheEvictListener;
import shop.ink3.api.user.membership.entity.Membership;
import shop.ink3.api.user.membership.repository.MembershipRepository;
import shop.ink3.api.user.user.entity.User;
import shop.ink3.api.user.user.entity.UserStatus;
import shop.ink3.api.user.user.repository.UserRepository;

/**
 * 실제 Redis가 필요하므로 포트를 지정한 경우에만 실행한다.
 * 예: redis-server --port 6390 후 mvn test -Dredis.test.port=6390
 */
@EnabledIfSystemProperty(named = "redis.test.port", matches = "\\d+")
@DataJpaTest(showSql = false, properties = {"spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${redis.test.port}", "spring.data.redis.password="})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // 커밋 이후 동작을 검증하기 위해 테스트 트랜잭션을 사용하지 않음
@ImportAutoConfiguration(RedisAutoConfiguration.class)
@Import({CartService.class, BookService.class, RedisConfig.class, CartCacheEvictListener.class})
class CartCacheIntegrationTest {

    @Autowired
    CartService cartService;
    @Autowired
    BookService bookService;
    @Autowired
    RedisTemplate<String, Object> redisTemplate;
    @Autowired
    UserRepository userRepository;
    @Autowired
    MembershipRepository membershipRepository;
    @Autowired
    BookRepository bookRepository;
    @Autowired
    PublisherRepository publisherRepository;
    @Autowired
    CategoryRepository categoryRepository;

    @MockitoBean
    MinioService minioService;
    @MockitoBean
    CouponStoreService couponStoreService;
    @MockitoBean
    CategoryService categoryService;
    @MockitoBean
    BookSearchService bookSearchService;

    private final List<Long> userIds = new ArrayList<>();
    private Long userId;
    private Publisher publisher;

    @BeforeEach
    void setUp() {
        Membership membership = membershipRepository.save(Membership.builder()
                .name("BASIC").conditionAmount(0).pointRate(1).createdAt(LocalDateTime.now())
                .build());
        String unique = String.valueOf(System.nanoTime());
        userId = userRepository.save(User.builder()
                .loginId("cart" + unique).password("password").name("tester")
                .email(unique + "@example.com").phone("010-0000-0000")
                .birthday(LocalDate.of(2000, 1, 1)).point(0).membership(membership)
                .status(UserStatus.ACTIVE).createdAt(LocalDateTime.now())
                .build()).getId();
        userIds.add(userId);
        publisher = publisherRepository.save(Publisher.builder().name("p" + System.nanoTime() % 1_000_000_000L).build());
        redisTemplate.delete(key());
    }

    @AfterEach
    void tearDown() {
        userIds.forEach(id -> redisTemplate.delete("cart:user:" + id));
    }

    @Test
    @DisplayName("캐시가 만료된 뒤 상품을 담아도 장바구니 전체가 조회된다")
    void addAfterExpiry() {
        add(book(18000));
        add(book(18000));
        expireCache();

        add(book(18000));

        assertThat(cartService.getCartItems(userId)).hasSize(3);
    }

    @Test
    @DisplayName("캐시가 만료된 뒤 수량을 바꿔도 장바구니 전체가 조회된다")
    void updateQuantityAfterExpiry() {
        CartResponse first = add(book(18000));
        add(book(18000));
        expireCache();

        cartService.updateCartQuantity(first.id(), new CartUpdateRequest(5));

        assertThat(cartService.getCartItems(userId))
                .extracting(CartResponse::quantity)
                .containsExactlyInAnyOrder(5, 1);
    }

    @Test
    @DisplayName("캐시된 상태에서 수량을 바꾸면 다음 조회에 반영된다")
    void updateQuantityWhileCached() {
        CartResponse item = add(book(18000));
        cartService.getCartItems(userId);

        cartService.updateCartQuantity(item.id(), new CartUpdateRequest(3));

        assertThat(cartService.getCartItems(userId)).extracting(CartResponse::quantity).containsExactly(3);
    }

    @Test
    @DisplayName("도서 가격이 바뀌면 장바구니에도 바뀐 가격이 조회된다")
    void priceChange() {
        Book book = book(18000);
        add(book);
        cartService.getCartItems(userId);
        Long categoryId = categoryRepository.save(Category.builder().name("root").path("").build()).getId();

        bookService.updateBook(book.getId(), new BookUpdateRequest(book.getIsbn(), "title", "contents",
                "description", LocalDate.of(2024, 1, 1), 20000, 15000, 100, BookStatus.AVAILABLE, true,
                book.getThumbnailUrl(), publisher.getName(), List.of(categoryId), List.of(), List.of()), null);

        assertThat(cartService.getCartItems(userId)).extracting(CartResponse::saleBookPrice).containsExactly(15000);
    }

    private Book book(int salePrice) {
        return bookRepository.save(Book.builder()
                .isbn(String.valueOf(System.nanoTime() % 10_000_000_000_000L)).title("title").contents("contents")
                .description("description").publisher(publisher).publishedAt(LocalDate.of(2024, 1, 1))
                .originalPrice(20000).salePrice(salePrice).quantity(100).isPackable(true)
                .totalRating(0L).reviewCount(0L).likeCount(0L)
                .thumbnailUrl("https://example.com/image.jpg").status(BookStatus.AVAILABLE)
                .build());
    }

    private CartResponse add(Book book) {
        return cartService.addCartItem(new CartRequest(userId, book.getId(), 1));
    }

    private String key() {
        return "cart:user:" + userId;
    }

    private void expireCache() {
        redisTemplate.expire(key(), Duration.ofMillis(100));
        try {
            Thread.sleep(300);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        assertThat(redisTemplate.hasKey(key())).isFalse();
    }
}
