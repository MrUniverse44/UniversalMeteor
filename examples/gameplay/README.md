# Gameplay 19 — ejemplos
- ActionPlanExample.java: compilación y ejecución sin SDK. Debe imprimir Current: 2, Prepared: 2, STOPPED (orden relativo al timeline; join espera el efecto).
- BukkitGameplayExample.java: composición clásica en ciclo de vida del plugin, menú e ítem administrado. Añadir bukkit-menus y SDK Spigot/Paper como provided; llamar los métodos según la clase.
- Para PacketEvents, añadir módulos optativos y ambas features de GAMEPLAY-19-EXTRA-SERVICES.md; comprobar PacketEvents habilitado antes de iniciar feature. No hay importador automático de configuraciones YAML v3.
