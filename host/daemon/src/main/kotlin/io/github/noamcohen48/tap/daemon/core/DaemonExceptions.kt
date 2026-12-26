package io.github.noamcohen48.tap.daemon.core

class UnknownClientConnectionException(
    id: String,
) : NoSuchElementException("Unknown client connection $id")

class UnknownAttachedDeviceException(
    id: String,
) : NoSuchElementException("Unknown AttachedDevice $id")

/** A call on an attached device by a connection that does not own it. Maps to PERMISSION_DENIED. */
class NotOwnerException(
    attachedDeviceId: String,
    clientConnectionId: String,
) : RuntimeException("AttachedDevice $attachedDeviceId is not owned by client connection $clientConnectionId")

/** A request the daemon cannot serve in its current state; maps to FAILED_PRECONDITION. */
open class DaemonPreconditionException(
    message: String,
) : RuntimeException(message)

/** A second Observe stream for a connection that already has one. */
class DuplicateClientObserveException(
    id: String,
) : DaemonPreconditionException("Client connection $id already has an Observe stream")

/** A new connection attempted after daemon shutdown began. */
class DaemonClosingException : DaemonPreconditionException("Daemon is shutting down")

/** A held connection's name is already taken by another held connection. */
class HeldNameTakenException(
    name: String,
) : DaemonPreconditionException("A held client connection named '$name' already exists")

/** Observe on a held connection, which has no stream by definition. */
class HeldConnectionObserveException(
    id: String,
) : DaemonPreconditionException("Client connection $id is held: it has no Observe stream")
