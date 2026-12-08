package shop.ink3.api.order.cart.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import shop.ink3.api.order.cart.entity.Cart;

public interface CartRepository extends JpaRepository<Cart, Long> {
    List<Cart> findByUserId(Long userId);

    List<Cart> findAllByUserIdAndIdIn(Long userId, List<Long> cartIds);

    void deleteAllByUserId(Long userId);

    Cart findByUserIdAndBookId(Long userId, Long bookId);

    @Query("select c.user.id from Cart c where c.book.id = :bookId")
    List<Long> findUserIdsByBookId(@Param("bookId") Long bookId);
}
