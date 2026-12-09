package com.patient.io.dto;

import lombok.Data;

@Data
public class SubscribeToggleDTO {
    private String templateKey;
    private Boolean enabled;
}
