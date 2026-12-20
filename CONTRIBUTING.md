# Contribuir a JumpVoice

JumpVoice es un proyecto **source-available**: el código es público para
consulta, pero no es open source según OSI. Leé `LICENSE` y `CLA.md` antes de
contribuir.

## Acuerdo de licencia de contribuyente (CLA)

Toda contribución (código, documentación, pruebas o parches) requiere aceptar
`CLA.md`. Al abrir un pull request que incluya una contribución, agregá este
comentario en el PR:

> I have read and agree to the JumpVoice CLA (`CLA.md`).

## Reglas del repositorio

- Usá **Conventional Commits** en todos los commits (`feat(scope): ...`,
  `fix(scope): ...`, `docs: ...`, `test(scope): ...`).
- El código, identificadores, comentarios y mensajes de commit van en inglés.
  El spec, los planes y la documentación de release van en español. El README y
  las guías de uso están disponibles en inglés y español.
- No subas claves de firma, keystores, credenciales, secretos de AdMob/Play ni
  artefactos de build.
- El código Rust propio debe mantener `#![forbid(unsafe_code)]` y no puede usar
  `unsafe` ni trucos de memoria (`Box::leak`, `mem::forget`, `transmute`,
  `ptr::read/write`, `ManuallyDrop::drop`, `*_from_raw_parts`). Sin FFI manual:
  UniFFI es el único puente entre Rust y Kotlin.
- Ejecutá las pruebas y verificaciones indicadas en el plan correspondiente
  antes de abrir el PR.

## Documentación

- [Guía de uso (español)](docs/es/user-guide.md)
- [User Guide (English)](docs/en/user-guide.md)
- [Spec de diseño](docs/superpowers/specs/2026-12-20-jumpvoice-mesh-intercom-design.md)
- [Planes de implementación](docs/superpowers/plans/)
- [Política de licencia](docs/release/licencia-politica.md)

## Licencia

Al contribuir aceptás que tu contribución se licencie bajo la JumpVoice
Source-Available License y el CLA del proyecto.
