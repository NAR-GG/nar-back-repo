package com.toy.nar.domain.participant.repository;

import com.toy.nar.domain.participant.entity.PlayerRiotAccountHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PlayerRiotAccountHistoryRepository extends JpaRepository<PlayerRiotAccountHistory, Long> {

	List<PlayerRiotAccountHistory> findByPlayerIdOrderByIdDesc(Long playerId);
}
