package com.adri1711.randomevents.guard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Pure in-memory singleton start reservation. This class deliberately has no
 * Bukkit dependency so identity exclusion and lease lifecycle stay explicit.
 */
public final class StartReservationGuard {
	public enum Rejection {
		CLOSED,
		INVALID_IDENTITY,
		SAME_TYPE,
		SAME_ARENA,
		SINGLE_SESSION_LIMIT
	}

	/** Immutable identity supplied by the Bukkit-facing adapter. */
	public static final class Identity {
		private final String typeKey;
		private final Set<String> arenaKeys;

		public Identity(String typeKey, Collection<String> arenaKeys) {
			this.typeKey = typeKey;
			this.arenaKeys = arenaKeys == null ? Collections.emptySet()
					: Collections.unmodifiableSet(new LinkedHashSet<String>(arenaKeys));
		}

		public String getTypeKey() {
			return typeKey;
		}

		public Set<String> getArenaKeys() {
			return arenaKeys;
		}
	}

	/** Opaque identity token; equality is object identity. */
	public static final class Lease {
		private Lease() {
		}
	}

	/** Outcome of one reservation attempt. */
	public static final class Attempt<T> {
		private final T value;
		private final Lease lease;
		private final Rejection rejection;

		private Attempt(T value, Lease lease, Rejection rejection) {
			this.value = value;
			this.lease = lease;
			this.rejection = rejection;
		}

		private static <T> Attempt<T> accepted(T value, Lease lease) {
			return new Attempt<T>(value, lease, null);
		}

		public static <T> Attempt<T> rejected(Rejection rejection) {
			return new Attempt<T>(null, null, rejection);
		}

		public boolean isAccepted() {
			return rejection == null;
		}

		public T getValue() {
			return value;
		}

		public Lease getLease() {
			return lease;
		}

		public Rejection getRejection() {
			return rejection;
		}
	}

	private static final class Reservation {
		private final Lease lease;
		private final Set<IdentityValue> identities;

		private Reservation(Lease lease, Set<IdentityValue> identities) {
			this.lease = lease;
			this.identities = identities;
		}
	}

	private static final class IdentityValue {
		private final String typeKey;
		private final Set<String> arenaKeys;

		private IdentityValue(String typeKey, Set<String> arenaKeys) {
			this.typeKey = typeKey;
			this.arenaKeys = arenaKeys;
		}

		@Override
		public boolean equals(Object other) {
			if (this == other) {
				return true;
			}
			if (!(other instanceof IdentityValue)) {
				return false;
			}
			IdentityValue identity = (IdentityValue) other;
			return typeKey.equals(identity.typeKey) && arenaKeys.equals(identity.arenaKeys);
		}

		@Override
		public int hashCode() {
			return 31 * typeKey.hashCode() + arenaKeys.hashCode();
		}
	}

	private Reservation current;
	private boolean accepting = true;

	/**
	 * Reserve before invoking {@code factory}. The callback runs outside the
	 * monitor while the lease is held, so reentrant/concurrent starts are denied.
	 * A null or throwing callback releases only its own lease.
	 */
	public <T> Attempt<T> start(Collection<Identity> identities, Function<Lease, T> factory) {
		Objects.requireNonNull(factory, "factory");
		Set<IdentityValue> requested = copyAndValidate(identities);
		if (requested == null || requested.isEmpty()) {
			return Attempt.rejected(Rejection.INVALID_IDENTITY);
		}

		final Lease lease;
		synchronized (this) {
			if (!accepting) {
				return Attempt.rejected(Rejection.CLOSED);
			}
			if (current != null) {
				return Attempt.rejected(classify(current.identities, requested));
			}
			lease = new Lease();
			current = new Reservation(lease, requested);
		}

		try {
			T value = factory.apply(lease);
			if (value == null) {
				release(lease);
				throw new IllegalStateException("Start factory returned null");
			}
			return Attempt.accepted(value, lease);
		} catch (RuntimeException | Error failure) {
			release(lease);
			throw failure;
		}
	}

	public synchronized boolean isCurrent(Lease lease) {
		return lease != null && current != null && current.lease == lease;
	}

	public synchronized boolean isBusy() {
		return current != null;
	}

	public synchronized boolean isAccepting() {
		return accepting;
	}

	/** Add an identity to a currently owned reservation, without a lease gap. */
	public synchronized boolean addIdentity(Lease lease, Identity identity) {
		if (lease == null || current == null || current.lease != lease) {
			return false;
		}
		Set<IdentityValue> addition = copyAndValidate(Collections.singletonList(identity));
		if (addition == null || addition.isEmpty()) {
			return false;
		}
		Set<IdentityValue> union = new LinkedHashSet<IdentityValue>(current.identities);
		union.addAll(addition);
		current = new Reservation(current.lease, Collections.unmodifiableSet(union));
		return true;
	}

	/** Release only the lease object currently held. Stale tokens are harmless. */
	public synchronized boolean release(Lease lease) {
		if (lease == null || current == null || current.lease != lease) {
			return false;
		}
		current = null;
		return true;
	}

	/** Refuse future starts while retaining current ownership for orderly cleanup. */
	public synchronized void stopAccepting() {
		accepting = false;
	}

	/**
	 * Drop ownership only after the adapter has cancelled plugin tasks. This
	 * guard remains closed for the rest of its enable generation.
	 */
	public synchronized void clearAfterShutdown() {
		accepting = false;
		current = null;
	}

	private static Set<IdentityValue> copyAndValidate(Collection<Identity> identities) {
		if (identities == null || identities.isEmpty()) {
			return null;
		}
		Set<IdentityValue> copy = new LinkedHashSet<IdentityValue>();
		for (Identity identity : new ArrayList<Identity>(identities)) {
			if (identity == null || identity.typeKey == null || identity.arenaKeys == null
					|| identity.arenaKeys.isEmpty()) {
				return null;
			}
			String type = identity.typeKey.trim().toUpperCase(Locale.ROOT);
			if (type.isEmpty()) {
				return null;
			}
			Set<String> arenas = new LinkedHashSet<String>();
			for (String arena : identity.arenaKeys) {
				if (arena == null || arena.trim().isEmpty()) {
					return null;
				}
				arenas.add(arena.trim());
			}
			if (arenas.isEmpty()) {
				return null;
			}
			copy.add(new IdentityValue(type, Collections.unmodifiableSet(arenas)));
		}
		return Collections.unmodifiableSet(copy);
	}

	private static Rejection classify(Set<IdentityValue> active, Set<IdentityValue> requested) {
		for (IdentityValue left : active) {
			for (IdentityValue right : requested) {
				if (left.typeKey.equals(right.typeKey)) {
					return Rejection.SAME_TYPE;
				}
			}
		}
		for (IdentityValue left : active) {
			for (IdentityValue right : requested) {
				for (String key : left.arenaKeys) {
					if (right.arenaKeys.contains(key)) {
						return Rejection.SAME_ARENA;
					}
				}
			}
		}
		return Rejection.SINGLE_SESSION_LIMIT;
	}
}
