"""Expected installed identities for Helix candidate acceptance."""

APPLICATION_IDS = {
    "consumer": "com.hilex.agent",
    "developer": "com.hilex.agent.advanced",
}


def instrumentation_runner(package):
    return f"{package}.test/com.hilex.app.HelixAndroidJUnitRunner"


def require_candidate_package(flavor, package):
    expected = APPLICATION_IDS[flavor]
    if package != expected:
        raise ValueError(f"Expected {flavor} package {expected}, found {package!r}")
