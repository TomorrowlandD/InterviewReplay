package com.interviewreplay.entity.dto;

import java.util.List;

public record QaList(
        List<QaItem> items,
        int qaCount,
        boolean qaManuallyModified) {
}
