package com.faforever.client.teammatchmaking;

import com.faforever.client.player.LeaderboardRating;
import com.faforever.commons.lobby.MatchmakerInfo.MatchmakerQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

public class MatchmakerReachTest {

  /** The server matches 1v1 searches that have waited if their means differ by at most 382.2 at a deviation of 50. */
  @ParameterizedTest
  @CsvSource({"1500, true", "1882, true", "1118, true", "1883, false", "1117, false"})
  public void testOneVersusOneIsNearIfTheServerCanMatchIt(int searchMean, boolean near) {
    assertThat(isAnySearchNear(queue(1, searchMean), rating(1500, 50, 100)), is(near));
  }

  @ParameterizedTest
  @CsvSource({"0, 500, true", "0, 1500, false", "5, 1000, true", "5, 1500, false", "10, 1500, true", "11, 1500, true"})
  public void testNewPlayersAreMatchedBelowTheirRatingInOneVersusOne(int games, int searchMean, boolean near) {
    assertThat(isAnySearchNear(queue(1, searchMean), rating(1500, 50, games)), is(near));
  }

  @ParameterizedTest
  @CsvSource({"50, 1699, true", "50, 1301, true", "50, 1700, false", "50, 1300, false",
              "99.9, 1699, true", "100, 1599, true", "100, 1600, false", "200, 1599, true"})
  public void testTeamQueueIsNearInsideTheRangeForTheDeviation(double deviation, int searchMean, boolean near) {
    assertThat(isAnySearchNear(queue(4, searchMean), rating(1500, deviation, 100)), is(near));
  }

  @Test
  public void testAnySearchIsEnough() {
    assertThat(isAnySearchNear(queue(1, 200, 2600, 1500), rating(1500, 50, 100)), is(true));
    assertThat(isAnySearchNear(queue(2, 200, 2600, 1500), rating(1500, 50, 100)), is(true));
  }

  @Test
  public void testNothingIsNearWithoutSearches() {
    assertThat(isAnySearchNear(queue(1), rating(1500, 50, 100)), is(false));
    assertThat(isAnySearchNear(queue(2), rating(1500, 50, 100)), is(false));
  }

  @Test
  public void testNothingIsNearAnUncertainRating() {
    assertThat(isAnySearchNear(queue(1, 1500), rating(1500, 200.1, 100)), is(false));
    assertThat(isAnySearchNear(queue(2, 1500), rating(1500, 200.1, 100)), is(false));
  }

  @Test
  public void testNothingIsNearWithoutRating() {
    assertThat(isAnySearchNear(queue(1, 1500), null), is(false));
    assertThat(isAnySearchNear(queue(2, 1500), null), is(false));
  }

  /** Two more players than searches: some of them search as a party. */
  @ParameterizedTest
  @CsvSource({"1, 1, 0, 5", "1, 1, 4, 1", "1, 4, 1, 1", "1, 5, 1, 1", "1, 5, 2, 1", "1, 6, 0, 0", "1, 3, 4, 3",
              "2, 4, 0, 2", "2, 4, 1, 2", "2, 5, 0, 1", "2, 5, 2, 1"})
  public void testThoseFarAwayCountOnlyWhileTheyLeaveRoomForTheParty(int partySize, int near, int far, int missing) {
    Integer[] means = IntStream.range(0, near + far)
                               .mapToObj(index -> index < near ? 1500 : 2500)
                               .toArray(Integer[]::new);
    MatchmakerQueue queue = queue(4, near + far + 2, means);

    assertThat(MatchmakerReach.getMissingPlayers(queue, rating(1500, 50, 100), partySize), is(missing));
    assertThat(MatchmakerReach.getMissingPlayers(queue, rating(1500, 150, 100), partySize), is(missing));
  }

  @Test
  public void testOneMorePlayerIsEnoughInOneVersusOne() {
    assertThat(MatchmakerReach.getMissingPlayers(queue(1, 1500, 1500, 2500), rating(1500, 50, 100), 1), is(1));
  }

  private static boolean isAnySearchNear(MatchmakerQueue queue, LeaderboardRating rating) {
    return MatchmakerReach.getMissingPlayers(queue, rating, 1) < 2 * queue.getTeamSize();
  }

  private static LeaderboardRating rating(double mean, double deviation, int games) {
    return new LeaderboardRating(deviation, mean, games);
  }

  private static MatchmakerQueue queue(int teamSize, Integer... searchMeans) {
    return queue(teamSize, searchMeans.length, searchMeans);
  }

  private static MatchmakerQueue queue(int teamSize, int players, Integer[] searchMeans) {
    List<Integer> means = List.of(searchMeans);
    return new MatchmakerQueue("queue", OffsetDateTime.now(), 10, teamSize, players,
                               means.stream().map(mean -> List.of(mean - 100, mean + 100)).toList(),
                               means.stream().map(mean -> List.of(mean - 200, mean + 200)).toList());
  }
}
