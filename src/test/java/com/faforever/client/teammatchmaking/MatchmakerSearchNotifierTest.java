package com.faforever.client.teammatchmaking;

import com.faforever.client.builders.MatchmakerQueueInfoBuilder;
import com.faforever.client.builders.PlayerInfoBuilder;
import com.faforever.client.domain.api.Leaderboard;
import com.faforever.client.domain.server.MatchmakerQueueInfo;
import com.faforever.client.domain.server.PartyInfo;
import com.faforever.client.domain.server.PartyInfo.PartyMember;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fx.FxApplicationThreadExecutor;
import com.faforever.client.i18n.I18n;
import com.faforever.client.main.event.OpenTeamMatchmakingEvent;
import com.faforever.client.navigation.NavigationHandler;
import com.faforever.client.net.ConnectionState;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.PersistentNotification;
import com.faforever.client.notification.TransientNotification;
import com.faforever.client.player.LeaderboardRating;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.NotificationPrefs;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.lobby.MatchmakerInfo;
import com.faforever.commons.lobby.MatchmakerInfo.MatchmakerQueue;
import javafx.beans.property.SimpleObjectProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import reactor.core.scheduler.Schedulers;
import reactor.test.publisher.TestPublisher;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

public class MatchmakerSearchNotifierTest extends ServiceTest {

  private static final String LADDER = "ladder1v1";
  private static final String TWO = "tmm2v2";
  private static final String FOUR = "tmm4v4_full_share";

  private static final int NEAR = 1500;
  private static final int FAR = 2300;

  @Mock
  private FafServerAccessor fafServerAccessor;
  @Mock
  private TeamMatchmakingService teamMatchmakingService;
  @Mock
  private PlayerService playerService;
  @Mock
  private NotificationService notificationService;
  @Mock
  private NavigationHandler navigationHandler;
  @Mock
  private I18n i18n;
  @Mock
  private FxApplicationThreadExecutor fxApplicationThreadExecutor;
  @Spy
  private NotificationPrefs notificationPrefs;

  @InjectMocks
  private MatchmakerSearchNotifier instance;

  private final TestPublisher<MatchmakerInfo> matchmakerInfoPublisher = TestPublisher.create();
  private final SimpleObjectProperty<ConnectionState> connectionState = new SimpleObjectProperty<>(
      ConnectionState.CONNECTED);
  private final PartyInfo party = new PartyInfo();

  private PlayerInfo player;
  private MatchmakerQueueInfo ladder;
  private MatchmakerQueueInfo four;

  @BeforeEach
  public void setUp() {
    LeaderboardRating rating = new LeaderboardRating(50, NEAR, 100);
    player = PlayerInfoBuilder.create()
                              .defaultValues()
                              .leaderboardRatings(Map.of(LADDER, rating, TWO, rating, FOUR, rating))
                              .get();
    setPartySize(1);
    ladder = createQueue(1, LADDER);
    createQueue(2, TWO);
    four = createQueue(4, FOUR);

    lenient().when(fxApplicationThreadExecutor.asScheduler()).thenReturn(Schedulers.immediate());
    lenient().when(fafServerAccessor.getEvents(MatchmakerInfo.class)).thenReturn(matchmakerInfoPublisher.flux());
    lenient().when(fafServerAccessor.connectionStateProperty()).thenReturn(connectionState);
    lenient().when(playerService.getCurrentPlayer()).thenReturn(player);
    lenient().when(teamMatchmakingService.getParty()).thenReturn(party);
    lenient().when(teamMatchmakingService.isReadyToSearch()).thenReturn(true);
    lenient().when(i18n.get(anyString(), any(Object[].class))).thenAnswer(invocation -> {
      Object[] arguments = invocation.getRawArguments();
      return arguments[0] + List.of((Object[]) arguments[1]).toString();
    });
    lenient().when(i18n.getOrDefault(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(0));

    setTime(Instant.EPOCH);
    instance.afterPropertiesSet();
    receive(queue(LADDER, 1), queue(TWO, 2), queue(FOUR, 4));
  }

  @Test
  public void testNotifiesOnceWhenSomebodyNearStartsToSearch() {
    receive(queue(LADDER, 1, NEAR));

    verify(notificationService).addNotification(any(TransientNotification.class));
    PersistentNotification notification = getOffer();
    assertThat(notification.text(), is("teammatchmaking.notification.search.message[ladder1v1]"));

    clearInvocations(notificationService);
    receive(queue(LADDER, 1, NEAR));
    receive(queue(LADDER, 1, NEAR, NEAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testNoNotificationForSearchFarAway() {
    receive(queue(LADDER, 1, FAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testNoNotificationForWhoeverSearchedBefore() {
    reconnect();

    receive(queue(LADDER, 1, NEAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testNotifiesOnceTheQueueIsLoaded() {
    reconnect();
    lenient().when(teamMatchmakingService.getQueue(LADDER)).thenReturn(Optional.empty());
    receive(queue(LADDER, 1));
    receive(queue(LADDER, 1, NEAR));
    verifyNoInteractions(notificationService);

    lenient().when(teamMatchmakingService.getQueue(LADDER)).thenReturn(Optional.of(ladder));
    receive(queue(LADDER, 1, NEAR));

    getOffer();
  }

  @Test
  public void testNotifiesOnceThePlayerIsLoaded() {
    reconnect();
    lenient().when(playerService.getCurrentPlayer()).thenReturn(null);
    receive(queue(LADDER, 1));
    verifyNoInteractions(notificationService);

    lenient().when(playerService.getCurrentPlayer()).thenReturn(player);
    receive(queue(LADDER, 1, NEAR));

    getOffer();
  }

  @Test
  public void testNoNotificationForWhoeverSearchedBeforeTheQueueWasLoaded() {
    reconnect();
    lenient().when(teamMatchmakingService.getQueue(LADDER)).thenReturn(Optional.empty());
    receive(queue(LADDER, 1, NEAR));

    lenient().when(teamMatchmakingService.getQueue(LADDER)).thenReturn(Optional.of(ladder));
    receive(queue(LADDER, 1, NEAR, NEAR));
    verifyNoInteractions(notificationService);

    receive(queue(LADDER, 1));
    receive(queue(LADDER, 1, NEAR));
    getOffer();
  }

  @Test
  public void testMessagesBeforeLoadingAreForgottenWithTheConnection() {
    reconnect();
    lenient().when(teamMatchmakingService.getQueue(LADDER)).thenReturn(Optional.empty());
    receive(queue(LADDER, 1));

    reconnect();
    lenient().when(teamMatchmakingService.getQueue(LADDER)).thenReturn(Optional.of(ladder));
    receive(queue(LADDER, 1, NEAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testNoNotificationForQueueWithoutRating() {
    player.setLeaderboardRatings(Map.of(FOUR, new LeaderboardRating(50, NEAR, 100)));

    receive(queue(LADDER, 1, NEAR), queue(FOUR, 4, nearSearches(4)));

    assertThat(getOffer().text(), is("teammatchmaking.notification.search.message[tmm4v4_full_share]"));
  }

  @Test
  public void testNoNotificationWhilePlayerCanNotSearch() {
    lenient().when(teamMatchmakingService.isReadyToSearch()).thenReturn(false);

    receive(queue(LADDER, 1, NEAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testNoNotificationAboutOwnSearchOrThoseWhoSearchedAlong() {
    ladder.setMatchingStatus(MatchingStatus.SEARCHING);
    lenient().when(teamMatchmakingService.isReadyToSearch()).thenReturn(false);
    receive(queue(LADDER, 1, NEAR));
    receive(queue(LADDER, 1, NEAR, NEAR));

    ladder.setMatchingStatus(null);
    lenient().when(teamMatchmakingService.isReadyToSearch()).thenReturn(true);
    receive(queue(LADDER, 1, NEAR));

    verifyNoInteractions(notificationService);

    receive(queue(LADDER, 1));
    receive(queue(LADDER, 1, NEAR));

    getOffer();
  }

  @Test
  public void testNoNotificationAboutTheTeamQueueThePlayerJustLeft() {
    four.setMatchingStatus(MatchingStatus.SEARCHING);
    lenient().when(teamMatchmakingService.isReadyToSearch()).thenReturn(false);
    receive(queue(FOUR, 4, nearSearches(8)));

    four.setMatchingStatus(null);
    lenient().when(teamMatchmakingService.isReadyToSearch()).thenReturn(true);
    receive(queue(FOUR, 4, nearSearches(7)));

    verifyNoInteractions(notificationService);
  }

  @ParameterizedTest
  @CsvSource({"1, 3, false", "1, 4, true", "1, 7, true", "1, 8, false", "1, 9, false",
              "2, 4, true", "2, 6, true", "2, 7, false"})
  public void testTeamQueueNeedsHalfOfTheGameAndRoomForTheParty(int partySize, int playersSearching, boolean notified) {
    setPartySize(partySize);

    receive(queue(FOUR, 4, nearSearches(playersSearching)));

    if (notified) {
      getOffer();
    } else {
      verifyNoInteractions(notificationService);
    }
  }

  @ParameterizedTest
  @CsvSource({"1, 2, 3, 1, true", "1, 2, 2, 2, true", "1, 2, 1, 3, false", "1, 2, 0, 4, false", "1, 2, 4, 1, false",
              "1, 4, 4, 4, true", "1, 4, 3, 5, false", "1, 4, 1, 4, true",
              "2, 4, 6, 1, true", "2, 4, 6, 3, true", "2, 4, 7, 1, false"})
  public void testOnlyThoseNearCountWhenThereAreEnoughPlayers(int partySize, int teamSize, int near, int far,
                                                             boolean notified) {
    setPartySize(partySize);

    receive(queue(teamSize == 2 ? TWO : FOUR, teamSize, searches(near, far)));

    if (notified) {
      getOffer();
    } else {
      verifyNoInteractions(notificationService);
    }
  }

  @Test
  public void testNotificationStaysWhenSomebodyFarAwayCompletesTheNumber() {
    receive(queue(TWO, 2, searches(3, 0)));
    getOffer();

    receive(queue(TWO, 2, searches(3, 1)));
    verify(notificationService, never()).removeNotification(any());
  }

  @Test
  public void testNotifiesAgainWhenOnlyThePlayerIsMissingAmongThoseNear() {
    receive(queue(FOUR, 4, searches(4, 4)));
    getOffer();
    setTime(Instant.EPOCH.plus(Duration.ofMinutes(30)));

    clearInvocations(notificationService);
    receive(queue(FOUR, 4, searches(6, 4)));
    verifyNoInteractions(notificationService);

    receive(queue(FOUR, 4, searches(7, 4)));
    getOffer();
  }

  @Test
  public void testToastNamesNoPlayersWhenThereAreEnough() {
    receive(queue(TWO, 2, searches(3, 1)));

    ArgumentCaptor<TransientNotification> captor = ArgumentCaptor.captor();
    verify(notificationService).addNotification(captor.capture());
    assertThat(captor.getValue().text(), is("teammatchmaking.notification.search.message[tmm2v2]"));
  }

  @Test
  public void testNoOneVersusOneForParty() {
    setPartySize(2);

    receive(queue(LADDER, 1, NEAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testToastOfOneVersusOneNamesTheQueue() {
    receive(queue(LADDER, 1, NEAR));

    ArgumentCaptor<TransientNotification> captor = ArgumentCaptor.captor();
    verify(notificationService).addNotification(captor.capture());
    assertThat(captor.getValue().text(), is("teammatchmaking.notification.search.message[ladder1v1]"));
  }

  @Test
  public void testToastOfTeamQueueNamesThePlayers() {
    receive(queue(FOUR, 4, nearSearches(5)));

    ArgumentCaptor<TransientNotification> captor = ArgumentCaptor.captor();
    verify(notificationService).addNotification(captor.capture());
    assertThat(captor.getValue().text(),
               is("teammatchmaking.notification.search.teamMessage[5, 8, tmm4v4_full_share]"));
  }

  @Test
  public void testNotifiesAgainWhenOnlyThePlayerIsMissing() {
    receive(queue(FOUR, 4, nearSearches(4)));
    PersistentNotification firstOffer = getOffer();
    setTime(Instant.EPOCH.plus(Duration.ofMinutes(30)));

    clearInvocations(notificationService);
    receive(queue(FOUR, 4, nearSearches(6)));
    verifyNoInteractions(notificationService);

    receive(queue(FOUR, 4, nearSearches(7)));
    verify(notificationService).removeNotification(firstOffer);
    getOffer();
  }

  @Test
  public void testOffersTheQueueWhereThePlayerHelpsMost() {
    receive(queue(LADDER, 1, NEAR), queue(FOUR, 4, nearSearches(7)), queue(TWO, 2, nearSearches(2)));

    assertThat(getOffer().text(), is("teammatchmaking.notification.search.message[tmm4v4_full_share]"));
  }

  @Test
  public void testOffersTheQueueThatNeedsTheFewestPlayers() {
    receive(queue(FOUR, 4, nearSearches(4)), queue(TWO, 2, nearSearches(3)));

    assertThat(getOffer().text(), is("teammatchmaking.notification.search.message[tmm2v2]"));
  }

  @Test
  public void testOneNotificationInHalfAnHourForAllQueues() {
    receive(queue(LADDER, 1, NEAR));
    clearInvocations(notificationService);

    setTime(Instant.EPOCH.plus(Duration.ofMinutes(30)).minusMillis(1));
    receive(queue(FOUR, 4, nearSearches(4)));
    verify(notificationService, never()).addNotification(any());

    setTime(Instant.EPOCH.plus(Duration.ofMinutes(30)));
    receive(queue(TWO, 2, nearSearches(2)));
    getOffer();
  }

  @Test
  public void testNotificationGoesWhenNobodyNearSearchesAnymore() {
    receive(queue(LADDER, 1, NEAR));
    PersistentNotification offer = getOffer();

    receive(queue(TWO, 2));
    receive(queue(LADDER, 1, NEAR, FAR));
    verify(notificationService, never()).removeNotification(any());

    receive(queue(LADDER, 1, FAR));
    verify(notificationService).removeNotification(offer);
  }

  @Test
  public void testNotificationGoesWhenThePlayerCanNotSearchAnymore() {
    receive(queue(LADDER, 1, NEAR));
    PersistentNotification offer = getOffer();

    lenient().when(teamMatchmakingService.isReadyToSearch()).thenReturn(false);
    receive(queue(TWO, 2));

    verify(notificationService).removeNotification(offer);
  }

  @Test
  public void testNotificationGoesWithTheConnection() {
    receive(queue(LADDER, 1, NEAR));
    PersistentNotification offer = getOffer();

    connectionState.set(ConnectionState.DISCONNECTED);

    verify(notificationService).removeNotification(offer);
  }

  @Test
  public void testJoinSearchesOnlyTheOfferedQueue() {
    receive(queue(FOUR, 4, nearSearches(4)));
    PersistentNotification offer = getOffer();

    offer.actions().getFirst().run();

    verify(teamMatchmakingService).joinQueues(List.of(four));
    verify(navigationHandler).navigateTo(any(OpenTeamMatchmakingEvent.class));
    verify(notificationService).removeNotification(offer);
  }

  @Test
  public void testToastJoinsOnlyOnce() {
    receive(queue(LADDER, 1, NEAR));
    ArgumentCaptor<TransientNotification> captor = ArgumentCaptor.captor();
    verify(notificationService).addNotification(captor.capture());

    captor.getValue().onAction().run();
    captor.getValue().onAction().run();

    verify(teamMatchmakingService).joinQueues(any());
  }

  @Test
  public void testNotNowIsQuietForTwoHours() {
    receive(queue(LADDER, 1, NEAR));
    PersistentNotification offer = getOffer();

    offer.actions().get(1).run();
    verify(notificationService).removeNotification(offer);
    clearInvocations(notificationService);

    setTime(Instant.EPOCH.plus(Duration.ofHours(2)).minusMillis(1));
    receive(queue(FOUR, 4, nearSearches(4)));
    verifyNoInteractions(notificationService);

    setTime(Instant.EPOCH.plus(Duration.ofHours(2)));
    receive(queue(TWO, 2, nearSearches(2)));
    getOffer();
    verify(teamMatchmakingService, never()).joinQueues(any());
  }

  @Test
  public void testDisableTurnsTheSettingOffAndSaysWhereItIs() {
    receive(queue(LADDER, 1, NEAR));
    PersistentNotification offer = getOffer();
    clearInvocations(notificationService);

    offer.actions().get(2).run();

    assertThat(notificationPrefs.isMatchmakerSearchToastEnabled(), is(false));
    verify(notificationService).removeNotification(offer);
    assertThat(getOffer().text(), is("teammatchmaking.notification.search.disabled[]"));
  }

  @Test
  public void testNoNotificationWhenDisabled() {
    notificationPrefs.setMatchmakerSearchToastEnabled(false);

    receive(queue(LADDER, 1, NEAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testNoNotificationWhenAllNotificationsAreDisabled() {
    notificationPrefs.setTransientNotificationsEnabled(false);

    receive(queue(LADDER, 1, NEAR));

    verifyNoInteractions(notificationService);
  }

  @Test
  public void testNoNotificationForMutedQueue() {
    notificationPrefs.getMutedMatchmakerSearchQueueIds().add(ladder.getId());

    receive(queue(LADDER, 1, NEAR), queue(FOUR, 4, nearSearches(4)));

    assertThat(getOffer().text(), is("teammatchmaking.notification.search.message[tmm4v4_full_share]"));
  }

  private void receive(MatchmakerQueue... queues) {
    matchmakerInfoPublisher.next(new MatchmakerInfo(List.of(queues)));
  }

  private void reconnect() {
    connectionState.set(ConnectionState.DISCONNECTED);
    connectionState.set(ConnectionState.CONNECTED);
  }

  private PersistentNotification getOffer() {
    ArgumentCaptor<PersistentNotification> captor = ArgumentCaptor.captor();
    verify(notificationService).addNotification(captor.capture());
    return captor.getValue();
  }

  private void setTime(Instant time) {
    instance.clock = Clock.fixed(time, ZoneOffset.UTC);
  }

  private void setPartySize(int size) {
    party.setMembers(IntStream.range(0, size)
                              .mapToObj(id -> new PartyMember(PlayerInfoBuilder.create().defaultValues().id(id).get()))
                              .toList());
  }

  private MatchmakerQueueInfo createQueue(int id, String name) {
    MatchmakerQueueInfo queue = MatchmakerQueueInfoBuilder.create()
                                                          .defaultValues()
                                                          .id(id)
                                                          .technicalName(name)
                                                          .leaderboard(new Leaderboard(id, "", "", name))
                                                          .get();
    lenient().when(teamMatchmakingService.getQueue(name)).thenReturn(Optional.of(queue));
    return queue;
  }

  private static Integer[] nearSearches(int count) {
    return searches(count, 0);
  }

  private static Integer[] searches(int near, int far) {
    return IntStream.range(0, near + far).mapToObj(index -> index < near ? NEAR : FAR).toArray(Integer[]::new);
  }

  private static MatchmakerQueue queue(String name, int teamSize, Integer... searchMeans) {
    List<List<Integer>> ranges = List.of(searchMeans).stream().map(mean -> List.of(mean - 200, mean + 200)).toList();
    return new MatchmakerQueue(name, OffsetDateTime.now(), 10, teamSize, searchMeans.length, List.of(), ranges);
  }
}
