import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import com.adri1711.randomevents.guard.StartReservationGuard;

/** Focused pure-JDK fixture. It is authored for the post-gate check and is not executed yet. */
public final class StartReservationGuardFixture {
	private static StartReservationGuard.Identity identity(String type, String arena) {
		return new StartReservationGuard.Identity(type, Collections.singleton(arena));
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	public static void main(String[] args) throws Exception {
		StartReservationGuard guard = new StartReservationGuard();
		AtomicInteger factories = new AtomicInteger();
		StartReservationGuard.Attempt<String> first = guard.start(
				Collections.singleton(identity("SG", "arena:a")), lease -> {
					factories.incrementAndGet();
					return "first";
				});
		require(first.isAccepted() && "first".equals(first.getValue()), "first reservation should be accepted");

		StartReservationGuard.Attempt<String> sameType = guard.start(
				Collections.singleton(identity("sg", "arena:b")), lease -> {
					factories.incrementAndGet();
					return "unexpected";
				});
		require(sameType.getRejection() == StartReservationGuard.Rejection.SAME_TYPE,
				"same type must be rejected before factory invocation");
		require(factories.get() == 1, "rejected start must not invoke factory");

		StartReservationGuard.Attempt<String> sameArena = guard.start(
				Collections.singleton(identity("SW", "arena:a")), lease -> "unexpected");
		require(sameArena.getRejection() == StartReservationGuard.Rejection.SAME_ARENA,
				"same arena must be rejected before factory invocation");
		StartReservationGuard.Attempt<String> differentPair = guard.start(
				Collections.singleton(identity("SW", "arena:b")), lease -> "unexpected");
		require(differentPair.getRejection() == StartReservationGuard.Rejection.SINGLE_SESSION_LIMIT,
				"different pair is still outside singleton support");

		require(guard.release(first.getLease()), "current lease should release");
		require(!guard.release(first.getLease()), "duplicate release should be harmless");
		StartReservationGuard.Attempt<String> allowedAfterRelease = guard.start(
				Collections.singleton(identity("SW", "arena:b")), lease -> "next");
		require(allowedAfterRelease.isAccepted(), "a new singleton can start after release");
		StartReservationGuard.Lease current = allowedAfterRelease.getLease();
		require(!guard.release(first.getLease()) && guard.isCurrent(current),
				"a stale token must not release a newer session");
		guard.release(current);

		AtomicInteger reentrantFactories = new AtomicInteger();
		StartReservationGuard.Attempt<String> reentrant = guard.start(
				Collections.singleton(identity("TNT_RUN", "arena:c")), lease -> {
					reentrantFactories.incrementAndGet();
					StartReservationGuard.Attempt<String> nested = guard.start(
							Collections.singleton(identity("PAINTBALL", "arena:d")), inner -> "unexpected");
					require(nested.getRejection() == StartReservationGuard.Rejection.SINGLE_SESSION_LIMIT,
							"reentrant start must see held reservation");
					return "outer";
				});
		require(reentrant.isAccepted(), "outer reentrant-test reservation should be accepted");
		require(reentrantFactories.get() == 1, "outer factory should run exactly once");
		guard.release(reentrant.getLease());

		AtomicInteger entered = new AtomicInteger();
		CountDownLatch factoryEntered = new CountDownLatch(1);
		CountDownLatch releaseFactory = new CountDownLatch(1);
		StartReservationGuard concurrentGuard = new StartReservationGuard();
		Thread builder = new Thread(() -> concurrentGuard.start(
				Collections.singleton(identity("SG", "arena:thread")), lease -> {
					entered.incrementAndGet();
					factoryEntered.countDown();
					try {
						releaseFactory.await();
					} catch (InterruptedException interrupted) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(interrupted);
					}
					return "thread";
				}));
		builder.start();
		factoryEntered.await();
		StartReservationGuard.Attempt<String> competing = concurrentGuard.start(
				Collections.singleton(identity("SW", "arena:other")), lease -> {
					entered.incrementAndGet();
					return "unexpected";
				});
		require(competing.getRejection() == StartReservationGuard.Rejection.SINGLE_SESSION_LIMIT,
				"simultaneous builder must be excluded");
		releaseFactory.countDown();
		builder.join();
		require(entered.get() == 1, "only one concurrent factory may execute");

		StartReservationGuard failing = new StartReservationGuard();
		try {
			failing.start(Collections.singleton(identity("SG", "arena:throw")), lease -> {
				throw new IllegalArgumentException("expected fixture failure");
			});
			throw new AssertionError("throwing factory must propagate");
		} catch (IllegalArgumentException expected) {
			require(!failing.isBusy(), "failed factory must release its own reservation");
		}
		StartReservationGuard.Attempt<String> afterFailure = failing.start(
				Arrays.asList(identity("SG", "arena:throw")), lease -> "recovered");
		require(afterFailure.isAccepted(), "valid start after failure should be accepted");
		failing.release(afterFailure.getLease());
		try {
			failing.start(Collections.singleton(identity("SG", "arena:null")), lease -> null);
			throw new AssertionError("null factory result must fail closed");
		} catch (IllegalStateException expected) {
			require(!failing.isBusy(), "null factory result must release its reservation");
		}
		StartReservationGuard.Attempt<String> parent = failing.start(
				Collections.singleton(identity("TOURNAMENT", "arena:parent")), lease -> "parent");
		require(parent.isAccepted(), "parent reservation should be accepted");
		require(failing.addIdentity(parent.getLease(), identity("SG", "arena:round")),
				"child round identity should join parent lease");
		require(failing.isCurrent(parent.getLease()), "round gap must retain parent lease");
		failing.stopAccepting();
		require(failing.isBusy(), "stopAccepting must retain the live lease");
		require(failing.start(Collections.singleton(identity("SW", "arena:new")), lease -> "unexpected")
				.getRejection() == StartReservationGuard.Rejection.CLOSED, "closed guard must reject new starts");
		require(failing.release(parent.getLease()), "cleanup may release after stopAccepting");
		failing.clearAfterShutdown();
		require(!failing.isAccepting() && !failing.isBusy(), "shutdown remains closed and clears reservation");
	}
}
