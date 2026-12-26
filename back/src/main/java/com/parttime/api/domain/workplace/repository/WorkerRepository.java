package com.parttime.api.domain.workplace.repository;

import com.parttime.api.entity.Worker;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WorkerRepository extends JpaRepository<Worker, Long> {

    Optional<Worker> findByWorkplaceIdAndName(Long workplaceId, String name);
}
