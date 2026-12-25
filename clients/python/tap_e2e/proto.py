"""The server API's ``tap.v1`` messages, for tools that store or exchange them.

Recordings, event logs and other documents embed ``tap.v1`` messages (a ``Selector``, a
``Command``, an ``Error``); this module is their public home. Import the per-file modules to
generate code against them (``from tap_e2e.proto import selector_pb2``: protobuf registers each
``.proto`` file once per process, so a tool's own generated code must import these rather than
generate ``tap.v1`` again), or the messages by name (``tap_e2e.proto.Command``).

``tap_e2e.proto.Selector`` is the message; ``tap_e2e.Selector`` is the builder that wraps one
(``Selector.from_proto`` / ``to_proto``). Experimental: it follows the server API's ``tap.v1``
schema and may change in any release. Generated ``*_pb2_grpc`` modules are also exposed for
clients that need shared RPC capabilities without creating a ``TapConnection``.
"""

from ._gen import *  # noqa: F401,F403
from ._gen import (  # noqa: F401
    app_map_pb2,
    app_map_pb2_grpc,
    app_pb2,
    app_pb2_grpc,
    client_connection_pb2,
    client_connection_pb2_grpc,
    command_pb2,
    device_log_pb2,
    device_log_pb2_grpc,
    device_pb2,
    device_pb2_grpc,
    event_log_pb2,
    evidence_pb2,
    evidence_pb2_grpc,
    failure_pb2,
    history_pb2,
    history_pb2_grpc,
    selector_pb2,
    test_pb2,
    test_pb2_grpc,
    watch_pb2,
    watch_pb2_grpc,
)
