package shop.ink3.api.user.point.history.eventListener;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import shop.ink3.api.user.point.policy.service.PointPolicyService;

@RequiredArgsConstructor
@Component
public class SignupPointEventListener {
    private final PointPolicyService pointPolicyService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSignup(SignupPointEvent event) {
        pointPolicyService.assignSignupPoint(event.userId()); // @Async + REQUIRES_NEW
    }
}
