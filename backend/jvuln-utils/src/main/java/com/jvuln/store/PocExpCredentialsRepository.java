package com.jvuln.store;

import com.jvuln.store.entity.PocExpCredentials;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PocExpCredentialsRepository extends JpaRepository<PocExpCredentials, Long> {
}
