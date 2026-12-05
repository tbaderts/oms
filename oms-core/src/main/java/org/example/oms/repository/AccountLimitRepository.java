package org.example.oms.repository;

import java.util.Optional;

import org.example.oms.model.AccountLimit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import jakarta.persistence.LockModeType;

/** Pre-trade limits per account (SPEC-0103), read-only to the application. */
public interface AccountLimitRepository extends JpaRepository<AccountLimit, String> {

    /**
     * The account's limits under a row lock ({@code SELECT … FOR UPDATE}) held until the transaction
     * ends. Creates for one account are serialised by it from the open-exposure check to commit, so two
     * concurrent creates cannot both spend the same exposure (SPEC-0103 AC-8).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AccountLimit> findLockedByAccount(String account);
}
