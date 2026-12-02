package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code PUT /admin/ai-provider/model}: the router0 model id to use, e.g. {@code
 * gemini-4-argon}. Also the optional body of {@code POST /admin/ai-provider/test}.
 */
public record AiModelInput(
    @NotBlank(message = "model is required")
        @Size(max = 200, message = "model must be at most 200 characters")
        @Pattern(
            regexp = MODEL_PATTERN,
            message = "model may only use letters, digits and . _ - : / @ +")
        String model) {

  public static final String MODEL_PATTERN = "^\\s*[A-Za-z0-9._:/@+\\-]+\\s*$";
}
