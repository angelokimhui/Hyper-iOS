# Upstream and reference notes

Hyper iOS is an independent MIT project. It borrows ideas, measurements and interface conventions from the projects below; no third-party source code is vendored in this repository at this time.

| Project | License | Pin referenced | Used for |
| --- | --- | --- | --- |
| [akshaynexus/OneiOS](https://github.com/akshaynexus/OneiOS) | MIT (own code); kernel patches APSL-2.0 etc. | `e4d40073cb95b2e7641466afaeca9a758407db11` (main, 2026-12-25) | Primary integration reference: stage-only switch beside Android, iKernel engine wiring, bridge model, Oryon/Adreno 830 notes and port stages. Its XNU/Gunyah engine paths are not carried over. |
| [akshaynexus/OneOS](https://github.com/akshaynexus/OneOS) (`oneios` branch) | GPL-3.0 (per its LICENSE) | `f3d30f2bef6003df2f63734d9ab93a54f2fa1140` | Reference for the OneOS iOS page layout and UX (large title, cards, footer primary button, terminal/probe). Not bundled or copied. |
| [fahadalijaved/OneOS](https://github.com/fahadalijaved/OneOS) | see repo | — | Concept ancestry: container hot-switch model and companion app foundation (as credited by OneiOS). |
| [WeWaffles/OneLineage](https://github.com/WeWaffles/OneLineage) | see repo | — | Concept ancestry for OneOS-style switching (as credited by OneiOS). |
| [tiann/iDroid](https://github.com/tiann/iDroid) | GPL-3.0 | upstream `main`/`beta` (currently `1054a7f279561da848945908e1e1187bc6198443`, 2026-12-26) | **Runtime engine source**: iKernel (native arm64 iOS processes + syscall shim) is the only runtime engine Hyper iOS targets. |
| [angelokimhui/iDroid](https://github.com/angelokimhui/iDroid) | GPL-3.0 | fork `main` (`d138bad`, 2026-12-26), tracking upstream | **Runtime build source**: Hyper iOS carries its panel-link changes directly in this fork's `kernel/` and merges upstream changes there; `.github/workflows/ikernel.yml` builds from the fork without build-time source patching. |
| [superboyyy/hakios-arm64e-dada](https://github.com/superboyyy/hakios-arm64e-dada) | mixed; see its LICENSES/NOTICE | `f1ae906fcc43ba8f763663257724ba938fb820ab` | Hardware facts and bring-up clues for Xiaomi 15 (panel, audio CS35L43, touch, GPU, bluetooth status). Requires unlocked bootloader; not used as executable code. |
| [7Night-kqx/UniXNU-dada](https://github.com/7Night-kqx/UniXNU-dada) | see repo | `81981cdf679620bcd30457d1d518d3b93d753434` | Reading only: Xiaomi 15 UEFI/UFS/board facts; not usable under locked bootloader. |
| [1xmxl/xiaomi15-dada-ios26](https://github.com/1xmxl/xiaomi15-dada-ios26) | see repo/notices | main as of 2026-12-25 | Reading only: Xiaomi 15 iOS 26 community port notes, including unsolved cellular/data state. |
| [UniXNU](https://github.com/UniXNU/UniXNU), [Droid-VM](https://github.com/Droid-VM), [metal2vulkan](https://github.com/steelbrain/metal2vulkan), [Mesa/Turnip](https://gitlab.freedesktop.org/mesa/mesa), [Darling](https://github.com/darlinghq/darling) | respective licenses | — | Upstream GPU/runtime foundations behind OneiOS/iDroid; no code here. |

## Notes on OneiOS facts used

- OneiOS's **iKernel** engine (based on the iDroid runtime) is the only runtime path Hyper iOS targets, paired with an OneOS-style app/stage/switch shell. OneiOS's other engine paths are intentionally ignored.
- OneiOS's **SM8750 Oryon rule**: all cores are P-class (Qualcomm implementer `0x51`), so the slowest cores are lent to the guest as E vCPUs instead of treating them as real little cores. Xiaomi 15 capacities are **792** (6×) and **1024** (2×), not Samsung S25's 765.
- OneiOS's Galaxy S25 record uses **Adreno 830 v2**, KGSL, Turnip + `metal2vulkan`, 15 pwrlevels, and 2D fallback when `/dev/udmabuf` is missing. Xiaomi 15 has `/dev/udmabuf` present (64 MiB/1024), so the accelerated path is at least probeable later.
- OneiOS's profile manifest names `iPhone18,2` for iOS 27.x; iDroid beta defaults to iOS 27.2.1 on iPhone 14. Hyper iOS does not pin a guest target yet; choose one that matches the staged iKernel runtime.
- Hyper iOS has **no XNU, hosted XNU or Gunyah/KVM engine path**. iKernel in userspace is the runtime plan; `/dev/gunyah` presence on the phone is only a measured probe fact.
- `.github/workflows/ikernel.yml` builds iDroid's `kernel/` (`ikernel`) and `fwprep` from the Hyper iOS fork `angelokimhui/iDroid` (`main`, currently `d138bad`) on manual dispatch. The fork holds the Hyper iOS iKernel panel-link changes directly; upstream `tiann/iDroid` updates are merged into the fork separately. The resulting binary is GPL-3.0-or-later and is packaged with `LICENSE.ikernel` and `SOURCE.txt`; no iDroid source is vendored in this repository. The fork's full tree (shared headers, `tools/fwprep`, build scripts) remains in use for building the runtime.

## No code copied

The Hyper iOS app, scripts, tests, profile and docs were written for this repository. The keystore in `app/keystore/` is a public, non-secret key generated for consistent CI app signatures. No Apple, Xiaomi, Qualcomm, Samsung or third-party binaries are included.
