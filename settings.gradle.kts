// Repository resolution has two modes:
// - Normal machines: the public google() / mavenCentral() / gradlePluginPortal().
// - The author's build VM: Java TLS is reset by the egress proxy, so when
//   AMATEUR_LOCAL_MIRROR=1 is set, dependencies resolve through the local
//   curl-backed mirror instead (see build.sh; VM-local helper, not shipped).
pluginManagement {
    repositories {
        if (System.getenv("AMATEUR_LOCAL_MIRROR") == "1") {
            maven { url = uri("http://127.0.0.1:18080/google"); isAllowInsecureProtocol = true }
            maven { url = uri("http://127.0.0.1:18080/central"); isAllowInsecureProtocol = true }
            maven { url = uri("http://127.0.0.1:18080/plugins"); isAllowInsecureProtocol = true }
        } else {
            google()
            mavenCentral()
            gradlePluginPortal()
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (System.getenv("AMATEUR_LOCAL_MIRROR") == "1") {
            maven { url = uri("http://127.0.0.1:18080/google"); isAllowInsecureProtocol = true }
            maven { url = uri("http://127.0.0.1:18080/central"); isAllowInsecureProtocol = true }
        } else {
            google()
            mavenCentral()
        }
    }
}
rootProject.name = "AmateurMusic"
include(":app")
