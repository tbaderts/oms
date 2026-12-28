package org.omslab.core.repository;

import org.omslab.core.model.Account;
import org.springframework.data.jpa.repository.JpaRepository;

/** Account reference data (SPEC-0102), read-only to the application. */
public interface AccountRepository extends JpaRepository<Account, String> {

    boolean existsByAccountIdAndActiveTrue(String accountId);
}
