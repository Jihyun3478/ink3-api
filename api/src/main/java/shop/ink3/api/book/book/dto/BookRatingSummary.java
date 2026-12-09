package shop.ink3.api.book.book.dto;

public record BookRatingSummary(Long totalRating, Long reviewCount) {
    public double averageRating() {
        if (reviewCount == null || reviewCount == 0) {
            return 0.0;
        }
        return totalRating / (double) reviewCount;
    }
}
