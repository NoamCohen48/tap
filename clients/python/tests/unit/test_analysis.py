"""``connection.analysis``: uploads to AnalysisService and the typed results."""
import grpc
import pytest

from tap_e2e import HeapClassesQuery, JavaHeap, TapClient, TapError
from tap_e2e import _gen as pb
from tap_e2e.analysis import ANALYSIS_CHUNK_BYTES

from .conftest import TOKEN


@pytest.fixture
def connection(fake):
    with TapClient.create(fake.address, TOKEN) as tap:
        yield tap.connect("analysis")


def test_a_trace_is_uploaded_in_chunks_with_its_queries(fake, connection, tmp_path):
    data = bytes(range(256)) * ((ANALYSIS_CHUNK_BYTES // 256) + 1)
    trace = tmp_path / "launch.perfetto-trace"
    trace.write_bytes(data)
    fake.analysis.trace_response = pb.AnalyzeTraceResponse(
        startups=[pb.AppStartup(package_name="com.shop", startup_type="cold", ts_ns=5, duration_ns=500,
                                time_to_initial_display_ns=480)],
        frames=[pb.PackageFrames(package_name="com.shop", frames=[
            pb.TraceFrame(duration_ns=16, jank_types=[]),
            pb.TraceFrame(duration_ns=40, expected_duration_ns=16, jank_types=["App Deadline Missed"]),
        ])],
        heap_classes=[pb.HeapClass(class_name="java.lang.String", heap="app", instances=3, shallow_bytes=72)],
        sql=[pb.SqlResult(columns=["n", "s"], rows=[pb.SqlRow(values=[pb.SqlValue(long_value=7), pb.SqlValue()])])],
        trace_processor_version="Perfetto v60.0",
    )

    result = connection.analysis.trace(
        trace, startups=True, frames_of=["com.shop"],
        heap_classes=HeapClassesQuery(heap=JavaHeap.ALL, package_name="com.shop"), sql=["SELECT 7 AS n, NULL AS s"],
        timeout=30,
    )

    header = fake.analysis.headers[0]
    assert header.client_connection_id == connection.id
    assert header.size_bytes == len(data)
    assert header.startups and list(header.frame_packages) == ["com.shop"]
    assert header.heap_classes.heap == pb.JAVA_HEAP_ALL and header.heap_classes.package_name == "com.shop"
    assert header.timeout_ms == 30_000
    assert fake.analysis.uploads == [data]

    startup = result.startups[0]
    assert (startup.startup_type, startup.duration_ns, startup.time_to_initial_display_ns) == ("cold", 500, 480)
    assert startup.time_to_full_display_ns is None
    frames = result.frames["com.shop"]
    assert [frame.janky for frame in frames] == [False, True]
    assert frames[0].expected_duration_ns is None and frames[1].expected_duration_ns == 16
    assert result.heap_classes[0].shallow_bytes == 72
    assert result.sql[0].as_dicts() == [{"n": 7, "s": None}]
    assert result.trace_processor_version == "Perfetto v60.0"


def test_heap_classes_true_counts_the_app_heap(fake, connection, tmp_path):
    dump = tmp_path / "app.hprof"
    dump.write_bytes(b"x")
    connection.analysis.trace(dump, heap_classes=True)
    query = fake.analysis.headers[0].heap_classes
    assert query.heap == pb.JAVA_HEAP_APP and not query.include_unreachable and query.package_name == ""


def test_a_trace_analysis_must_ask_for_something(fake, connection, tmp_path):
    trace = tmp_path / "t.perfetto-trace"
    trace.write_bytes(b"x")
    with pytest.raises(ValueError):
        connection.analysis.trace(trace)
    with pytest.raises(TypeError):
        connection.analysis.trace(trace, frames_of="com.shop")
    with pytest.raises(FileNotFoundError):
        connection.analysis.trace(tmp_path / "missing", startups=True)
    assert fake.analysis.headers == []


def test_a_server_refusal_is_a_tap_error(fake, connection, tmp_path):
    trace = tmp_path / "t.perfetto-trace"
    trace.write_bytes(b"x")
    fake.analysis.error = (grpc.StatusCode.FAILED_PRECONDITION, "Cannot run Trace Processor: start the server with --trace-processor PATH")
    with pytest.raises(TapError, match="--trace-processor"):
        connection.analysis.trace(trace, startups=True)


def test_leaks_map_sharks_findings(fake, connection, tmp_path):
    dump = tmp_path / "after.hprof"
    dump.write_bytes(b"hprof")
    fake.analysis.leaks_response = pb.FindLeaksResponse(
        application_leaks=[pb.HeapLeak(signature="abc", short_description="LeakingActivity", traces=["root -> leak"])],
        library_leaks=[pb.HeapLeak(signature="def", short_description="InputMethodManager", library_description="Android bug",
                                   retained_heap_bytes=100, retained_object_count=3)],
        unreachable_objects=2, metadata={"Build.VERSION.SDK_INT": "34"}, analysis_duration_ms=900,
    )

    leaks = connection.analysis.leaks(dump, compute_retained_size=False)

    assert fake.analysis.headers[0].skip_retained_size
    assert fake.analysis.uploads == [b"hprof"]
    app = leaks.application_leaks[0]
    assert (app.short_description, app.library_description, app.retained_heap_bytes) == ("LeakingActivity", None, None)
    assert app.traces == ("root -> leak",)
    library = leaks.library_leaks[0]
    assert (library.library_description, library.retained_heap_bytes, library.retained_object_count) == ("Android bug", 100, 3)
    assert leaks.metadata == {"Build.VERSION.SDK_INT": "34"} and leaks.unreachable_objects == 2


def test_a_mapping_is_uploaded_before_the_file_with_its_size(fake, connection, tmp_path):
    dump, mapping = tmp_path / "after.hprof", tmp_path / "mapping.txt"
    dump.write_bytes(b"hprof")
    mapping.write_bytes(b"com.shop.Cart -> a.b:\n")

    connection.analysis.leaks(dump, mapping=mapping)
    connection.analysis.trace(dump, heap_classes=True, mapping=mapping)
    connection.analysis.leaks(dump)

    assert [header.mapping_size_bytes for header in fake.analysis.headers] == [22, 22, 0]
    assert fake.analysis.mappings == [mapping.read_bytes(), mapping.read_bytes(), b""]
    assert fake.analysis.uploads == [b"hprof"] * 3
    with pytest.raises(ValueError, match="heap_classes"):
        connection.analysis.trace(dump, startups=True, mapping=mapping)
    with pytest.raises(FileNotFoundError):
        connection.analysis.leaks(dump, mapping=tmp_path / "missing.txt")


def test_a_cpu_profile_report_links_stacks_to_functions(fake, connection, tmp_path):
    profile, mapping = tmp_path / "feed.perf.data", tmp_path / "mapping.txt"
    profile.write_bytes(b"PERFILE2")
    mapping.write_bytes(b"com.shop.Cart -> a.b:\n")
    fake.analysis.profile_response = pb.AnalyzeCpuProfileResponse(
        functions=[
            pb.CpuProfileFunction(name="com.shop.Cart.total", file="base.apk", self_samples=3, total_samples=3, self_event_count=300, total_event_count=300),
            pb.CpuProfileFunction(name="android.os.Looper.loop", file="framework.jar", total_samples=3, total_event_count=300),
        ],
        threads=[pb.CpuProfileThread(thread_id=7, process_id=7, name="com.shop", samples=3, event_count=300)],
        stacks=[pb.CpuProfileStack(thread_id=7, functions=[0, 1], samples=3, event_count=300)],
        event="cpu-clock", events=["cpu-clock"], samples=3, event_count=300, lost_samples=1,
        package_name="com.shop", android_api=34, simpleperf_version="1.build.1",
    )

    report = connection.analysis.cpu_profile(profile, event="cpu-clock", main_thread_only=True, stacks=True, mapping=mapping, timeout=30)

    header = fake.analysis.headers[0]
    assert (header.client_connection_id, header.size_bytes, header.mapping_size_bytes) == (connection.id, 8, 22)
    assert (header.event, header.main_thread_only, header.stacks, header.timeout_ms) == ("cpu-clock", True, True, 30_000)
    assert (fake.analysis.uploads, fake.analysis.mappings) == ([b"PERFILE2"], [mapping.read_bytes()])
    assert report.stacks[0].functions == (report.functions[0], report.functions[1])
    assert report.functions[0].name == "com.shop.Cart.total" and report.functions[1].self_samples == 0
    assert report.threads[0].is_main
    assert (report.event, report.samples, report.lost_samples, report.android_api) == ("cpu-clock", 3, 1, 34)
    fake.analysis.profile_response.ClearField("android_api")
    assert connection.analysis.cpu_profile(profile).android_api is None
