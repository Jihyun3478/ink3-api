package shop.ink3.api.review.review.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ReviewUpdateRequest {
    @NotBlank
    @Size(max = 50)
    private String title;
    @NotBlank
    private String content;
    @Min(1)
    @Max(5)
    private int rating;

    public ReviewUpdateRequest(String title, String content, int rating) {
        this.title = title;
        this.content = content;
        this.rating = rating;
    }
}
