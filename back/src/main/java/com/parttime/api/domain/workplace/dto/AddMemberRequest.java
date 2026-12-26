package com.parttime.api.domain.workplace.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;

@Getter
public class AddMemberRequest {

    // 직원 이름. 이 근무지에 같은 이름이 있으면 같은 사람으로 본다.
    @NotBlank
    @Size(max = 255)
    private String name;
}
