package shop.ink3.api.review.review.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import shop.ink3.api.book.book.entity.Book;
import shop.ink3.api.book.book.entity.BookStatus;
import shop.ink3.api.book.book.repository.BookRepository;
import shop.ink3.api.book.publisher.entity.Publisher;
import shop.ink3.api.book.publisher.repository.PublisherRepository;
import shop.ink3.api.common.uploader.MinioService;
import shop.ink3.api.elastic.service.BookSearchService;
import shop.ink3.api.order.order.entity.Order;
import shop.ink3.api.order.order.entity.OrderStatus;
import shop.ink3.api.order.order.repository.OrderRepository;
import shop.ink3.api.order.orderBook.entity.OrderBook;
import shop.ink3.api.order.orderBook.repository.OrderBookRepository;
import shop.ink3.api.review.review.controller.MeReviewController;
import shop.ink3.api.review.review.dto.ReviewRequest;
import shop.ink3.api.review.review.dto.ReviewUpdateRequest;
import shop.ink3.api.review.review.repository.ReviewRepository;
import shop.ink3.api.review.review.service.ReviewService;
import shop.ink3.api.review.reviewImage.repository.ReviewImageRepository;
import shop.ink3.api.user.membership.entity.Membership;
import shop.ink3.api.user.membership.repository.MembershipRepository;
import shop.ink3.api.user.point.history.service.PointService;
import shop.ink3.api.user.point.policy.entity.PointPolicy;
import shop.ink3.api.user.point.policy.repository.PointPolicyRepository;
import shop.ink3.api.user.point.policy.service.PointPolicyService;
import shop.ink3.api.user.user.entity.User;
import shop.ink3.api.user.user.entity.UserStatus;
import shop.ink3.api.user.user.repository.UserRepository;

@DataJpaTest(showSql = false, properties = {"minio.review-bucket=test", "logging.level.org.hibernate.SQL=warn"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ReviewService.class, PointPolicyService.class, PointService.class})
class ReviewIntegrityIntegrationTest {
    static final int REVIEW_POINT = 200;
    static final int IMAGE_REVIEW_POINT = 500;

    @Autowired ReviewService reviewService;
    @Autowired ReviewRepository reviewRepository;
    @Autowired ReviewImageRepository reviewImageRepository;
    @Autowired UserRepository userRepository;
    @Autowired BookRepository bookRepository;
    @Autowired OrderRepository orderRepository;
    @Autowired OrderBookRepository orderBookRepository;
    @Autowired PublisherRepository publisherRepository;
    @Autowired MembershipRepository membershipRepository;
    @Autowired PointPolicyRepository pointPolicyRepository;
    @MockitoBean MinioService minioService;
    @MockitoBean BookSearchService bookSearchService;

    MockMvc mockMvc;
    Membership membership;
    Publisher publisher;
    int seq;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MeReviewController(reviewService))
                .setControllerAdvice(new shop.ink3.api.common.advice.GlobalExceptionHandler()).build();
        if (pointPolicyRepository.count() == 0) {
            pointPolicyRepository.save(new PointPolicy("default", 5000, REVIEW_POINT, IMAGE_REVIEW_POINT, 1));
        }
        if (membershipRepository.count() == 0) {
            membershipRepository.save(Membership.builder().name("BASIC").conditionAmount(0).pointRate(1)
                    .isActive(true).isDefault(true).createdAt(LocalDateTime.now()).build());
        }
        membership = membershipRepository.findByIsDefault(true).orElseThrow();
        if (publisherRepository.count() == 0) {
            publisherRepository.save(Publisher.builder().name("publisher").build());
        }
        publisher = publisherRepository.findAll().get(0);
        org.mockito.Mockito.when(minioService.upload(any(), anyString())).thenReturn("key");
    }

    synchronized int next() {
        return ++seq;
    }

    User user() {
        int n = next();
        return userRepository.save(User.builder().loginId("u" + System.nanoTime() + n).password("pw").name("tester")
                .email(System.nanoTime() + "@example.com").phone("010-0000-0000").birthday(LocalDate.of(2000, 1, 1))
                .point(0).membership(membership).status(UserStatus.ACTIVE).createdAt(LocalDateTime.now()).build());
    }

    Book book() {
        return bookRepository.save(Book.builder().isbn(String.valueOf(System.nanoTime() % 10_000_000_000_000L))
                .title("title").contents("c").description("d").publisher(publisher)
                .publishedAt(LocalDate.of(2024, 1, 1)).originalPrice(20000).salePrice(18000).quantity(100)
                .isPackable(true).totalRating(0L).reviewCount(0L).likeCount(0L)
                .thumbnailUrl("https://example.com/i.jpg").status(BookStatus.AVAILABLE).build());
    }

    OrderBook orderBook(User user, Book book) {
        Order order = orderRepository.save(Order.builder().user(user).status(OrderStatus.DELIVERED)
                .orderedAt(LocalDateTime.now()).ordererName("tester").ordererPhone("010-0000-0000")
                .orderUUID("o" + System.nanoTime() + next()).build());
        return orderBookRepository.save(OrderBook.builder().order(order).book(book).price(18000).quantity(1).build());
    }

    long reviewsOf(Book b) {
        return reviewRepository.findAll().stream()
                .filter(r -> r.getOrderBook().getBook().getId().equals(b.getId())).count();
    }

    Book reload(Book book) {
        return bookRepository.findById(book.getId()).orElseThrow();
    }

    int point(User user) {
        return userRepository.findById(user.getId()).orElseThrow().getPoint();
    }

    @Test
    @DisplayName("리뷰를 삭제하면 도서의 평점 합계와 리뷰 수가 되돌아가고 같은 주문 도서에 다시 작성해도 한 건으로 집계된다")
    void deleteRestoresBookRating() {
        User u = user();
        Book b = book();
        OrderBook ob = orderBook(u, b);
        Long reviewId = reviewService.addReview(new ReviewRequest(u.getId(), ob.getId(), "t", "c", 5), null).id();
        assertThat(reload(b).getReviewCount()).isEqualTo(1L);
        assertThat(reload(b).getTotalRating()).isEqualTo(5L);

        reviewService.deleteReview(reviewId, u.getId());

        assertThat(reload(b).getReviewCount()).isZero();
        assertThat(reload(b).getTotalRating()).isZero();
        verify(bookSearchService).updateRatingAndReviewCount(b.getId(), 0.0, 0L);

        reviewService.addReview(new ReviewRequest(u.getId(), ob.getId(), "t", "c", 4), null);
        assertThat(reload(b).getReviewCount()).isEqualTo(1L);
        assertThat(reload(b).getTotalRating()).isEqualTo(4L);
    }

    @Test
    @DisplayName("수정한 평점은 도서의 평점 합계에 차이만큼 반영된다")
    void updateAppliesRatingDelta() {
        User u = user();
        Book b = book();
        OrderBook ob = orderBook(u, b);
        Long reviewId = reviewService.addReview(new ReviewRequest(u.getId(), ob.getId(), "t", "c", 5), null).id();

        reviewService.updateReview(reviewId, new ReviewUpdateRequest("t2", "c2", 2), null, u.getId());

        assertThat(reload(b).getReviewCount()).isEqualTo(1L);
        assertThat(reload(b).getTotalRating()).isEqualTo(2L);
    }

    @Test
    @DisplayName("다른 회원은 리뷰를 삭제할 수 없고, API는 403을 반환한다")
    void otherUserCannotDeleteReview() throws Exception {
        User owner = user();
        User other = user();
        Book b = book();
        OrderBook ob = orderBook(owner, b);
        Long reviewId = reviewService.addReview(new ReviewRequest(owner.getId(), ob.getId(), "t", "c", 5), null).id();

        int status = mockMvc.perform(delete("/me/reviews/{id}", reviewId).header("X-User-Id", other.getId()))
                .andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(403);
        assertThat(reviewRepository.existsById(reviewId)).isTrue();
        assertThat(reload(b).getReviewCount()).isEqualTo(1L);
    }

    @Test
    @DisplayName("글만 쓴 리뷰에 빈 파일 파트가 와도 일반 리뷰 포인트가 적립되고 이미지 행이 생기지 않는다")
    void emptyImagePartIsTextOnlyReview() {
        User u = user();
        Book b = book();
        OrderBook ob = orderBook(u, b);
        MockMultipartFile empty = new MockMultipartFile("images", "", "application/octet-stream", new byte[0]);

        Long reviewId = reviewService.addReview(new ReviewRequest(u.getId(), ob.getId(), "t", "c", 4),
                List.of(empty)).id();

        assertThat(point(u)).isEqualTo(REVIEW_POINT);
        assertThat(reviewImageRepository.findByReviewId(reviewId)).isEmpty();
    }

    @Test
    @DisplayName("동시에 리뷰를 등록해도 도서의 리뷰 수와 평점 합계가 유실되지 않는다")
    void concurrentReviewsKeepCounts() throws Exception {
        Book b = book();
        int n = 40;
        List<OrderBook> orderBooks = new ArrayList<>();
        List<User> users = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            User u = user();
            users.add(u);
            orderBooks.add(orderBook(u, b));
        }
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int idx = i;
            futures.add(pool.submit(() -> {
                start.await();
                reviewService.addReview(new ReviewRequest(users.get(idx).getId(), orderBooks.get(idx).getId(),
                        "t", "c", 5), null);
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertThat(reload(b).getReviewCount()).isEqualTo(n);
        assertThat(reload(b).getTotalRating()).isEqualTo(n * 5L);
    }
}
