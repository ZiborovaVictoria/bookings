package com.booking.repository;

import com.booking.domain.RoomStatistics;
import com.booking.domain.RoomStatistics.Pk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Repository for pre-aggregated daily room statistics.
 */
public interface RoomStatisticsRepository extends JpaRepository<RoomStatistics, Pk> {

    List<RoomStatistics> findByRoomIdAndDayBetweenOrderByDayAsc(UUID roomId,
                                                                LocalDate from,
                                                                LocalDate to);
}
