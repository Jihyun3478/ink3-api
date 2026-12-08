package shop.ink3.api.user.user.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import shop.ink3.api.user.membership.entity.Membership;
import shop.ink3.api.user.membership.repository.MembershipRepository;
import shop.ink3.api.user.point.history.eventListener.SignupPointEventListener;
import shop.ink3.api.user.point.history.service.PointService;
import shop.ink3.api.user.point.policy.entity.PointPolicy;
import shop.ink3.api.user.point.policy.repository.PointPolicyRepository;
import shop.ink3.api.user.point.policy.service.PointPolicyService;
import shop.ink3.api.user.user.dto.SocialUserCreateRequest;
import shop.ink3.api.user.user.dto.UserCreateRequest;
import shop.ink3.api.user.user.repository.UserRepository;

@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED) // 실제 커밋 시점을 검증하기 위해 테스트 트랜잭션을 사용하지 않음
@ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
@Import({UserService.class, PointPolicyService.class, PointService.class, SignupPointEventListener.class,
        SignupPointTransactionTest.AsyncConfig.class})
class SignupPointTransactionTest {

    @TestConfiguration
    @EnableAsync
    static class AsyncConfig {
        @Bean
        PasswordEncoder passwordEncoder() {
            return new BCryptPasswordEncoder();
        }
    }

    private static final int JOIN_POINT = 5000;

    @Autowired
    UserService userService;
    @Autowired
    UserRepository userRepository;
    @Autowired
    MembershipRepository membershipRepository;
    @Autowired
    PointPolicyRepository pointPolicyRepository;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    ThreadPoolTaskExecutor applicationTaskExecutor;

    @BeforeEach
    void setUp() {
        if (membershipRepository.findByIsDefault(true).isEmpty()) {
            membershipRepository.save(Membership.builder()
                    .name("BASIC").conditionAmount(0).pointRate(1)
                    .isActive(true).isDefault(true).createdAt(LocalDateTime.now())
                    .build());
        }
        if (pointPolicyRepository.count() == 0) {
            pointPolicyRepository.save(new PointPolicy("default", JOIN_POINT, 200, 500, 1));
        }
    }

    @Test
    @DisplayName("회원가입 커밋이 늦어져도 가입 포인트가 적립된다")
    void signupPointIsEarnedWhenCommitIsSlow() throws Exception {
        long userId = createWithSlowCommit(() -> userService.createUser(request("slow")).id());

        awaitAsyncTasks();

        assertThat(pointOf(userId)).isEqualTo(JOIN_POINT);
    }

    @Test
    @DisplayName("소셜 회원가입 커밋이 늦어져도 가입 포인트가 적립된다")
    void socialSignupPointIsEarnedWhenCommitIsSlow() throws Exception {
        SocialUserCreateRequest request = new SocialUserCreateRequest("social", "password", "tester",
                "social@example.com", "010-0000-0000", LocalDate.of(2000, 1, 1), "PAYCO", "provider-id");

        long userId = createWithSlowCommit(() -> userService.createSocialUser(request).id());

        awaitAsyncTasks();

        assertThat(pointOf(userId)).isEqualTo(JOIN_POINT);
    }

    @Test
    @DisplayName("동시에 가입해도 모든 회원에게 가입 포인트가 적립된다")
    void signupPointIsEarnedForConcurrentSignups() throws Exception {
        ExecutorService clients = Executors.newFixedThreadPool(16);
        List<Future<Long>> futures = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            String loginId = "concurrent" + i;
            futures.add(clients.submit(() -> userService.createUser(request(loginId)).id()));
        }
        List<Long> userIds = new ArrayList<>();
        for (Future<Long> future : futures) {
            userIds.add(future.get(60, TimeUnit.SECONDS));
        }
        clients.shutdown();

        awaitAsyncTasks();

        assertThat(userIds.stream().filter(id -> pointOf(id) != JOIN_POINT).count()).isZero();
    }

    private UserCreateRequest request(String loginId) {
        return new UserCreateRequest(loginId, "password", "tester", loginId + "@example.com", "010-0000-0000",
                LocalDate.of(2000, 1, 1));
    }

    /** 바깥 트랜잭션의 커밋을 늦춰, 비동기 작업이 커밋보다 먼저 실행될 수 있는 상황을 만든다. */
    private long createWithSlowCommit(Supplier<Long> signup) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Long userId = signup.get();
            sleep(500);
            return userId;
        });
    }

    private void awaitAsyncTasks() {
        sleep(100);
        var pool = applicationTaskExecutor.getThreadPoolExecutor();
        while (pool.getActiveCount() > 0 || !pool.getQueue().isEmpty()) {
            sleep(20);
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private int pointOf(long userId) {
        return userRepository.findById(userId).orElseThrow().getPoint();
    }
}
