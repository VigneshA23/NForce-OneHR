package com.nforce.onehr.dto;

import lombok.Builder;
import lombok.Data;

@Data @Builder
public class ResetPasswordResponse {
    private String tempPassword;
    private String message;
    /** The address the temporary password was emailed to; null when none was sent (inactive account, or no address to use). */
    private String emailedTo;
}
