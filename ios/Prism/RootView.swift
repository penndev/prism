import SwiftUI

enum AppTab: Hashable {
    case home, rules, logs, settings
}

enum AppRoute: Hashable {
    case subscribe(id: String?)
    case serverEdit(id: String?)
    case domainRules
    case ipRules
    case geoRules
}

struct RootView: View {
    @Environment(\.scenePhase) private var scenePhase
    @EnvironmentObject private var store: Store
    @State private var tab: AppTab = .home
    @State private var homePath: [AppRoute] = []
    @State private var rulesPath: [AppRoute] = []

    var body: some View {
        TabView(selection: $tab) {
            NavigationStack(path: $homePath) {
                HomeView(path: $homePath)
                    .navigationDestination(for: AppRoute.self) { route in
                        switch route {
                        case .subscribe(let id):
                            SubscribeView(subscriptionId: id)
                        case .serverEdit(let id):
                            ServerEditView(server: store.servers.first { $0.id == id })
                        default:
                            EmptyView()
                        }
                    }
            }
            .tabItem { Label(store.t("nav_home"), systemImage: "house") }
            .tag(AppTab.home)

            NavigationStack(path: $rulesPath) {
                RulesView(path: $rulesPath)
                    .navigationDestination(for: AppRoute.self) { route in
                        switch route {
                        case .domainRules:
                            RuleTextView(
                                titleKey: "rules_domain_title",
                                hintKey: "rules_domain_hint",
                                placeholderKey: "rules_domain_placeholder",
                                field: \.domains,
                            )
                        case .ipRules:
                            RuleTextView(
                                titleKey: "rules_ip_title",
                                hintKey: "rules_ip_hint",
                                placeholderKey: "rules_ip_placeholder",
                                field: \.ipRules,
                            )
                        case .geoRules: GeoRulesView()
                        default: EmptyView()
                        }
                    }
            }
            .tabItem { Label(store.t("nav_rules"), systemImage: "line.3.horizontal.decrease") }
            .tag(AppTab.rules)

            NavigationStack {
                LogsView()
            }
            .tabItem { Label(store.t("nav_logs"), systemImage: "list.bullet") }
            .tag(AppTab.logs)

            NavigationStack {
                SettingsView()
            }
            .tabItem { Label(store.t("nav_settings"), systemImage: "gearshape") }
            .tag(AppTab.settings)
        }
        .tint(.prismBlue)
        .overlay(alignment: .bottom) {
            if let snackbar = store.snackbar {
                Text(snackbar)
                    .font(.subheadline)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(.ultraThinMaterial, in: Capsule())
                    .padding(.bottom, 56)
                    .onAppear {
                        DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                            store.consumeSnackbar()
                        }
                    }
                    .id(snackbar)
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                TunnelController.shared.refresh()
            }
        }
    }
}
