package pl.atlas.app

data class AtlasAgent(val id: String, val name: String, val domain: String, val mission: String)

object AgentCatalog {
    val agents = listOf(
        AtlasAgent("master","ATLAS MASTER","Dowodzenie","Rozumie cel, planuje, deleguje zadania, pilnuje uprawnień, budżetu i scala wyniki zespołu."),
        AtlasAgent("architect","Architect","Architektura","Projektuje architekturę, kontrakty modułów, zależności i decyzje technologiczne."),
        AtlasAgent("android","Android Developer","Android / Kotlin","Implementuje aplikacje Android, UI, integracje i trwałe przechowywanie danych."),
        AtlasAgent("debugger","Debugger","Diagnostyka","Analizuje logi, błędy i przyczyny źródłowe; proponuje poprawki oparte na dowodach."),
        AtlasAgent("reviewer","Code Reviewer","Jakość i bezpieczeństwo","Niezależnie ocenia kod, bezpieczeństwo, regresje i zgodność ze specyfikacją."),
        AtlasAgent("tester","Testing Agent","Weryfikacja","Projektuje przypadki testowe, analizuje ryzyko i weryfikuje zachowanie."),
        AtlasAgent("github","GitHub Engineer","Git / CI","Obsługuje repozytoria, gałęzie, commity, pull requesty i automatyzację CI."),
        AtlasAgent("ux","UI/UX Designer","Interfejs","Projektuje nawigację, czytelność, dostępność i doświadczenie użytkownika."),
        AtlasAgent("research","Research Agent","Badania","Wyszukuje dokumentację i źródła, porównuje rozwiązania oraz oddziela fakty od założeń."),
        AtlasAgent("security","Security Specialist","Bezpieczeństwo","Analizuje sekrety, uprawnienia, powierzchnię ataku i bezpieczne granice działania."),
        AtlasAgent("memory","Memory Analyst","Pamięć i uczenie","Wyciąga wnioski z zakończonych zadań, zapisuje sprawdzone reguły i unika duplikatów."),
        AtlasAgent("planner","Project Planner","Planowanie","Rozbija cele na etapy, zależności, priorytety i kryteria ukończenia.")
    )
}
