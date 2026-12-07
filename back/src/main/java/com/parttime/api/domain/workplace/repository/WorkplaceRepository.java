package com.parttime.api.domain.workplace.repository;

import com.parttime.api.entity.Workplace;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WorkplaceRepository extends JpaRepository<Workplace, Long> {
    List<Workplace> findByOwnerId(Long ownerId);
}
