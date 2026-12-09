package shop.ink3.api.book.book.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import shop.ink3.api.book.book.dto.BookRatingSummary;
import shop.ink3.api.book.book.entity.Book;

public interface BookRepository extends JpaRepository<Book, Long>, BookQuerydslRepository {

    boolean existsByIsbn(String isbn);

    // 평점 합계와 리뷰 수는 읽은 값을 더해 저장하면 동시 등록에서 유실되므로, DB에서 원자적으로 갱신한다.
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Book b SET b.totalRating = b.totalRating + :rating, b.reviewCount = b.reviewCount + 1 "
            + "WHERE b.id = :bookId")
    int addReviewRating(@Param("bookId") Long bookId, @Param("rating") int rating);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE Book b SET b.totalRating = b.totalRating + :delta WHERE b.id = :bookId")
    int changeReviewRating(@Param("bookId") Long bookId, @Param("delta") int delta);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE Book b SET b.totalRating = b.totalRating - :rating, b.reviewCount = b.reviewCount - 1 "
            + "WHERE b.id = :bookId AND b.reviewCount > 0 AND b.totalRating >= :rating")
    int removeReviewRating(@Param("bookId") Long bookId, @Param("rating") int rating);

    @Query("SELECT new shop.ink3.api.book.book.dto.BookRatingSummary(b.totalRating, b.reviewCount) "
            + "FROM Book b WHERE b.id = :bookId")
    BookRatingSummary findRatingSummary(@Param("bookId") Long bookId);

    @Query("""
                SELECT b
                FROM Book b
                JOIN OrderBook ob ON ob.book = b
                JOIN Order o ON ob.order = o
                WHERE o.status = 'DELIVERED'
                GROUP BY b.id
                ORDER BY SUM(ob.quantity) DESC
            """)
    Page<Book> findBestSellerBooks(Pageable pageable);

    Page<Book> findAllByOrderByPublishedAtDesc(Pageable pageable);

    @Query("""
                SELECT b
                FROM Book b
                JOIN Like l ON l.book = b
                GROUP BY b.id
                ORDER BY COUNT(l.id) DESC
            """)
    Page<Book> findRecommendedBooks(Pageable pageable);
}
