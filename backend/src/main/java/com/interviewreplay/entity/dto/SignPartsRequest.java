package com.interviewreplay.entity.dto;

import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record SignPartsRequest(@NotEmpty List<Integer> partNumbers) {
}
