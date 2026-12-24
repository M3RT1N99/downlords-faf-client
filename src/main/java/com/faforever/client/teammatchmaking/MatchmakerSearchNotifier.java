package com.faforever.client.teammatchmaking;

import com.faforever.client.domain.server.MatchmakerQueueInfo;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fx.FxApplicationThreadExecutor;
import com.faforever.client.i18n.I18n;
import com.faforever.client.main.event.OpenTeamMatchmakingEvent;
import com.faforever.client.navigation.NavigationHandler;
import com.faforever.client.notification.Action;
import com.faforever.client.notification.DismissAction;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.PersistentNotification;
import com.faforever.client.notification.Severity;
import com.faforever.client.notification.TransientNotification;
import com.faforever.client.player.LeaderboardRating;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.NotificationPrefs;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.commons.lobby.MatchmakerInfo;
import com.faforever.commons.lobby.MatchmakerInfo.MatchmakerQueue;
import com.google.common.annotations.VisibleForTesting;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Displays a notification that offers to join a matchmaker queue when somebody near the player's rating starts to
 * search there (if enabled in settings).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MatchmakerSearchNotifier implements InitializingBean {

  private static final Duration QUIET_TIME = Duration.ofMinutes(30);
  private static final Duration QUIET_TIME_AFTER_NOT_NOW = Duration.ofHours(2);

  private final FafServerAccessor fafServerAccessor;
  private final TeamMatchmakingService teamMatchmakingService;
  private final PlayerService playerService;
  private final NotificationService notificationService;
  private final NavigationHandler navigationHandler;
  private final I18n i18n;
  private final NotificationPrefs notificationPrefs;
  private final FxApplicationThreadExecutor fxApplicationThreadExecutor;

  /** The first message about each queue that came before the queue or the player was loaded. */
  private final Map<String, MatchmakerQueue> messagesBeforeLoading = new HashMap<>();
  private final Map<MatchmakerQueueInfo, Demand> demandByQueue = new HashMap<>();
  private Instant quietUntil = Instant.MIN;
  private Offer offer;

  @VisibleForTesting
  Clock clock = Clock.systemUTC();

  @Override
  public void afterPropertiesSet() {
    fafServerAccessor.getEvents(MatchmakerInfo.class)
                     .publishOn(fxApplicationThreadExecutor.asScheduler())
                     .doOnNext(this::onMatchmakerInfo)
                     .doOnError(throwable -> log.error("Error processing matchmaker info", throwable))
                     .retry()
                     .subscribe();

    fafServerAccessor.connectionStateProperty().subscribe(_ -> {
      messagesBeforeLoading.clear();
      demandByQueue.clear();
      withdrawOffer();
    });
  }

  private void onMatchmakerInfo(MatchmakerInfo message) {
    PlayerInfo player = playerService.getCurrentPlayer();
    List<SearchedQueue> newlyShortQueues = new ArrayList<>();
    for (MatchmakerQueue queueMessage : message.getQueues()) {
      String queueName = queueMessage.getName();
      Optional<MatchmakerQueueInfo> info = teamMatchmakingService.getQueue(queueName);
      if (player == null || info.isEmpty()) {
        messagesBeforeLoading.putIfAbsent(queueName, queueMessage);
        continue;
      }

      MatchmakerQueue firstMessage = messagesBeforeLoading.remove(queueName);
      if (firstMessage != null) {
        updateDemand(createSearchedQueue(info.get(), firstMessage, player));
      }

      SearchedQueue queue = createSearchedQueue(info.get(), queueMessage, player);
      if (updateDemand(queue)) {
        newlyShortQueues.add(queue);
      }
    }

    if (offer != null
        && (demandByQueue.get(offer.queue()) == Demand.NONE || !teamMatchmakingService.isReadyToSearch())) {
      withdrawOffer();
    }

    Set<Integer> mutedQueueIds = notificationPrefs.getMutedMatchmakerSearchQueueIds();
    newlyShortQueues.stream()
                    .filter(queue -> !mutedQueueIds.contains(queue.info().getId()))
                    .min(Comparator.comparingInt(SearchedQueue::missingPlayers)
                                   .thenComparing(SearchedQueue::teamSize, Comparator.reverseOrder()))
                    .filter(_ -> mayNotify())
                    .ifPresent(this::offerToJoin);
  }

  private SearchedQueue createSearchedQueue(MatchmakerQueueInfo info, MatchmakerQueue message, PlayerInfo player) {
    LeaderboardRating rating = player.getLeaderboardRatings().get(info.getLeaderboard().technicalName());
    return new SearchedQueue(info, message, MatchmakerReach.getMissingPlayers(message, rating, getPartySize()));
  }

  /** Returns whether the queue needs the party more than before, which the first message about a queue can't tell. */
  private boolean updateDemand(SearchedQueue queue) {
    Demand demand = getDemand(queue);
    Demand previousDemand = demandByQueue.put(queue.info(), demand);
    return previousDemand != null && demand.compareTo(previousDemand) > 0;
  }

  private Demand getDemand(SearchedQueue queue) {
    if (queue.info().getMatchingStatus() == MatchingStatus.SEARCHING) {
      // The numbers contain the player's own search, and who else is there stays no news when it ends
      return Demand.WHOLE_PARTY;
    }

    int missingPlayers = queue.missingPlayers();
    int partySize = getPartySize();
    if (missingPlayers > queue.teamSize() || missingPlayers < partySize) {
      return Demand.NONE;
    }
    return missingPlayers == partySize ? Demand.WHOLE_PARTY : Demand.HALF_FULL;
  }

  private int getPartySize() {
    return teamMatchmakingService.getParty().getMembers().size();
  }

  private boolean mayNotify() {
    return notificationPrefs.isTransientNotificationsEnabled()
           && notificationPrefs.isMatchmakerSearchToastEnabled()
           && !clock.instant().isBefore(quietUntil)
           && teamMatchmakingService.isReadyToSearch();
  }

  private void offerToJoin(SearchedQueue queue) {
    withdrawOffer();
    quietUntil = clock.instant().plus(QUIET_TIME);

    String technicalName = queue.info().getTechnicalName();
    String queueName = i18n.getOrDefault(technicalName,
                                         TeamMatchmakingService.QUEUE_I18N_PATTERN.formatted(technicalName));
    String message = i18n.get("teammatchmaking.notification.search.message", queueName);
    int playersSearching = queue.message().getNumberOfPlayers();
    int playersInGame = 2 * queue.teamSize();
    // The number is of no use in 1v1, nor when there are enough players who are too far apart
    String toastMessage = queue.teamSize() == 1 || playersSearching >= playersInGame
        ? message
        : i18n.get("teammatchmaking.notification.search.teamMessage", playersSearching, playersInGame, queueName);
    notificationService.addNotification(
        new TransientNotification(i18n.get("teammatchmaking.notification.search.title"), toastMessage, null,
                                  this::acceptOffer));

    // The number of players changes while this one stays, so it doesn't name it
    PersistentNotification notification = new PersistentNotification(message, Severity.INFO, List.of(
        new Action(i18n.get("teammatchmaking.notification.search.join"), this::acceptOffer),
        new Action(i18n.get("teammatchmaking.notification.search.notNow"), this::postponeOffers),
        new Action(i18n.get("teammatchmaking.notification.search.disable"), this::disableOffers)));
    notificationService.addNotification(notification);
    offer = new Offer(queue.info(), notification);
  }

  private void acceptOffer() {
    // The toast can still be clicked after the offer is gone
    if (offer != null) {
      teamMatchmakingService.joinQueues(List.of(offer.queue()));
      withdrawOffer();
    }
    navigationHandler.navigateTo(new OpenTeamMatchmakingEvent());
  }

  private void postponeOffers() {
    quietUntil = clock.instant().plus(QUIET_TIME_AFTER_NOT_NOW);
    withdrawOffer();
  }

  private void disableOffers() {
    notificationPrefs.setMatchmakerSearchToastEnabled(false);
    withdrawOffer();
    notificationService.addNotification(
        new PersistentNotification(i18n.get("teammatchmaking.notification.search.disabled"), Severity.INFO,
                                   List.of(new DismissAction(i18n))));
  }

  private void withdrawOffer() {
    if (offer != null) {
      notificationService.removeNotification(offer.notification());
      offer = null;
    }
  }

  /** How much a queue needs the player's party, in ascending order. */
  private enum Demand {
    NONE,
    /** At least half of the players a game takes are there. */
    HALF_FULL,
    /** The party is all that is missing for a game. */
    WHOLE_PARTY
  }

  private record Offer(MatchmakerQueueInfo queue, PersistentNotification notification) {}

  private record SearchedQueue(MatchmakerQueueInfo info, MatchmakerQueue message, int missingPlayers) {

    int teamSize() {
      return message.getTeamSize();
    }
  }
}
