package org.smalltech.hashtaglocal_backend.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;

/**
 * Body of {@code POST /admin/complaint-channels} and {@code PUT /admin/complaint-channels/{id}}
 * (snake_case on the wire). {@code locality_hashtag} is the city's hashtag, with or without '#'.
 * {@code address} is normalised by platform: a WhatsApp number keeps only its digits (a 10-digit
 * number gets 91 in front), an X handle loses its '@'. An empty {@code issue_types} means every
 * type. {@code active} defaults to true.
 */
public record ComplaintChannelInput(
    @NotBlank(message = "locality_hashtag is required") @Size(max = 100) String localityHashtag,
    @NotBlank(message = "authority is required") @Size(max = 80) String authority,
    @NotNull(message = "platform is required") ComplaintPlatform platform,
    @NotBlank(message = "address is required") @Size(max = 255) String address,
    List<String> issueTypes,
    Boolean active) {}
