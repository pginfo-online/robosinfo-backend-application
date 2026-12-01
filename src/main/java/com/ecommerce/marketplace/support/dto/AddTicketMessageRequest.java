package com.ecommerce.marketplace.support.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AddTicketMessageRequest {

    @NotBlank(message = "Message cannot be blank")
    @Size(max = 4000, message = "Message must be at most 4000 characters")
    private String message;

    @Size(max = 10, message = "At most 10 attachments")
    private List<String> attachmentUrls;
    @Builder.Default
    private Boolean isInternalNote = false;
}
