package com.faforever.client.teammatchmaking;

import com.faforever.client.player.LeaderboardRating;
import com.faforever.commons.lobby.MatchmakerInfo.MatchmakerQueue;

import java.util.List;

/**
 * Tells how many players a matchmaker queue lacks for a game near a player's rating. All the server says about a search
 * is a range around the mean rating of its first player.
 */
final class MatchmakerReach {

  /** Above this deviation the player's rating says too little to compare it. */
  private static final double MAX_DEVIATION = 200;
  /** Below this deviation the "80 %" ranges count, else the narrower "75 %" ones, as in the other FAF clients. */
  private static final double SETTLED_DEVIATION = 100;

  // The values the server matches 1v1 searches with, see its config.py
  private static final double BETA = 240;
  private static final double MAX_SEARCH_EXPANSION = 0.25;
  private static final int NEWBIE_MIN_GAMES = 10;
  private static final double NEWBIE_BASE_MEAN = 500;

  private MatchmakerReach() {
    // Utility class
  }

  /**
   * How many players the queue lacks for a game near the rating, before the player's party joins. That is everybody the
   * game takes if nobody near the rating is searching, or if the player has no certain rating yet.
   */
  static int getMissingPlayers(MatchmakerQueue queue, LeaderboardRating rating, int partySize) {
    int teamSize = queue.getTeamSize();
    int playersInGame = 2 * teamSize;
    if (rating == null || rating.deviation() > MAX_DEVIATION) {
      return playersInGame;
    }

    boolean settled = rating.deviation() < SETTLED_DEVIATION;
    List<List<Integer>> ranges = settled ? queue.getBoundary80s() : queue.getBoundary75s();
    int searchesNear = (int) ranges.stream().filter(range -> isNear(range, rating, teamSize)).count();
    if (searchesNear == 0) {
      return playersInGame;
    }

    if (teamSize == 1) {
      // One more player is enough for whoever searches, however many search far from their rating
      return 1;
    }

    int missingPlayers = playersInGame - queue.getNumberOfPlayers();
    if (missingPlayers >= partySize) {
      return missingPlayers;
    }
    // With so many players there would be a game if their ratings were close, so those far away don't count
    return missingPlayers + ranges.size() - searchesNear;
  }

  private static boolean isNear(List<Integer> range, LeaderboardRating rating, int teamSize) {
    if (teamSize == 1) {
      return canMatch(rating, (range.getFirst() + range.getLast()) / 2.0);
    }
    return range.getFirst() < rating.mean() && rating.mean() < range.getLast();
  }

  /**
   * The server doesn't use the ranges for 1v1: it matches two searches if the quality of their game is good enough, and
   * is content with less the longer they wait. The opponent's deviation is unknown and taken to be the player's.
   */
  private static boolean canMatch(LeaderboardRating rating, double opponentMean) {
    double minQuality = 0.8 * getQuality(0, rating.deviation()) - MAX_SEARCH_EXPANSION;
    return getQuality(getMatchmakingMean(rating) - opponentMean, rating.deviation()) >= minQuality;
  }

  /** New players are matched as if they were weaker than their rating says. */
  private static double getMatchmakingMean(LeaderboardRating rating) {
    int games = rating.numberOfGames();
    if (games > NEWBIE_MIN_GAMES) {
      return rating.mean();
    }
    return ((NEWBIE_MIN_GAMES - games) * NEWBIE_BASE_MEAN + games * rating.mean()) / NEWBIE_MIN_GAMES;
  }

  /** The TrueSkill quality of a 1v1 between players of the same deviation. */
  private static double getQuality(double meanDifference, double deviation) {
    double performanceVariance = 2 * BETA * BETA;
    double variance = performanceVariance + 2 * deviation * deviation;
    return Math.sqrt(performanceVariance / variance) * Math.exp(-meanDifference * meanDifference / (2 * variance));
  }
}
