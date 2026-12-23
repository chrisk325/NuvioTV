import SwiftUI
import NuvioShared

struct PersonView: View {
    @EnvironmentObject private var app: AppModel
    let personId: Int32

    @State private var person: TmdbPersonDetail?
    @State private var failed = false
    @State private var showBio = false
    @FocusState private var bioFocused: Bool

    var body: some View {
        Group {
            if let person {
                ScrollView {
                    VStack(alignment: .leading, spacing: 40) {
                        HStack(alignment: .top, spacing: 60) {
                            RemoteImage(url: person.photo)
                                .frame(width: 320, height: 480)
                                .clipShape(RoundedRectangle(cornerRadius: 20))
                                .padding(12)
                                .glassPanel(cornerRadius: 32, tint: nil)
                            VStack(alignment: .leading, spacing: 16) {
                                Text(person.name).font(.largeTitle).bold()
                                Text([person.knownFor, person.birthday, person.placeOfBirth].compactMap { $0 }.joined(separator: "  ·  "))
                                    .foregroundStyle(.secondary)
                                if let bio = person.biography, !bio.isEmpty {
                                    // Focusable, so Up from "Known for" has somewhere to go and the
                                    // page can scroll back to the top; opens the full biography.
                                    Button { showBio = true } label: {
                                        Text(bio)
                                            .font(.callout)
                                            .lineLimit(10)
                                            .multilineTextAlignment(.leading)
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                            .padding(20)
                                    }
                                    .buttonStyle(GlassCardStyle(cornerRadius: 28, filled: true, scale: 1.02))
                                    .focused($bioFocused)
                                }
                            }
                        }
                        .padding(.horizontal, 80)
                        // Filmography split like Fusion: movies, then TV shows (most popular first).
                        let upToBio: (() -> Void)? = (person.biography?.isEmpty == false) ? { bioFocused = true } : nil
                        if person.movies.isEmpty && person.shows.isEmpty {
                            if !person.credits.isEmpty {
                                MetaRowView(title: "Known for", items: person.credits, onMoveUp: upToBio)
                            }
                        } else {
                            if !person.movies.isEmpty {
                                MetaRowView(title: "Movies", items: person.movies, onMoveUp: upToBio)
                            }
                            if !person.shows.isEmpty {
                                MetaRowView(title: "TV Shows", items: person.shows,
                                            onMoveUp: person.movies.isEmpty ? upToBio : nil)
                            }
                        }
                    }
                    .padding(.vertical, 60)
                }
            } else if failed {
                MessageView(title: "Couldn't load this person")
            } else {
                LoadingView()
            }
        }
        // Full screen like details: no tab bar.
        .toolbar(.hidden, for: .tabBar)
        .sheet(isPresented: $showBio) {
            if let person, let bio = person.biography {
                ScrollView {
                    VStack(alignment: .leading, spacing: 24) {
                        Text(person.name).font(.title2).bold()
                        Text(bio).font(.body)
                    }
                    .padding(60)
                    .focusable()
                }
            }
        }
        .task {
            guard person == nil else { return }
            person = try? await app.core.tmdbPerson(personId: personId)
            failed = person == nil
        }
    }
}
