# Villagov UI Mimarisi (Masaüstü ve Mobil Ayrımı)

Masaüstü (`1024px+`) ve mobil (`< 1024px`, `375px` öncelikli) arayüz tasarımları aynı Next.js projesi (`web/`) içinde **birbirinden ayrı klasörlerde** tutulur. Ortak olan katman yalnızca API çağrıları, filtre yardımcıları, takvim durumu ve işlem panelleridir.

## Klasör Yapısı

```text
web/src/
├── components/
│   ├── desktop/                    # Masaüstü tasarımı (1024px+)
│   │   ├── DesktopWorkspace.tsx
│   │   ├── DesktopSidebar.tsx      # 204px sabit sol menü
│   │   ├── DesktopTopStrip.tsx     # Üst başlık + işletme + görünüm seçici
│   │   ├── DesktopFilterBar.tsx    # Açık filtre çubuğu + kayıtlı filtreler
│   │   └── DesktopTimelineCalendar.tsx  # 172px sütunlu 14g/30g Gantt + rozetler
│   ├── mobile/                     # Mobil tasarımı (< 1024px, 375px)
│   │   ├── MobileWorkspace.tsx
│   │   ├── MobileTopBar.tsx        # İnce 2 satırlı üst başlık
│   │   ├── MobileFilterSheet.tsx   # Filtre ikonundan açılan alt panel
│   │   ├── MobileTimelineCalendar.tsx   # 100px sütunlu sade Gantt (kısa ad + renk)
│   │   └── MobileBottomNav.tsx     # 4 butonlu sabit alt başparmak çubuğu
│   ├── OperatorWorkspace.tsx       # İnce yönlendirici (desktop/mobile + ortak paneller)
│   ├── MonthlyCalendar.tsx         # Aylık tek villa takvimi (paylaşılan)
│   ├── CalendarCellContent.tsx     # Aylık takvim hücre katmanları
│   ├── ReservationDetailSheet.tsx  # variant="docked" (masaüstü) | "sheet" (mobil)
│   ├── CreateReservationSheet.tsx  # Paylaşılan rezervasyon formu
│   ├── AvailableFinderSheet.tsx    # Paylaşılan boş villa bulucu
│   ├── ManageEntitiesSheet.tsx     # Paylaşılan işletme/villa yönetimi (mobilde Çıkış Yap içerir)
│   └── BottomSheet.tsx             # Paylaşılan modal/alt panel kabuğu
├── hooks/
│   ├── useOperatorCalendar.ts      # Ortak veri, filtre, taşıma ve geri alma state'i
│   └── useIsDesktop.ts             # matchMedia("(min-width: 1024px)") hook'u
└── lib/
    └── filters.ts                  # Ortak filtre tipleri, sayacı ve localStorage kayıtları
```

## Bağımsız Değişiklik Kuralı

- **Yalnızca mobil tasarımı değiştirmek için:** `web/src/components/mobile/` altındaki dosyaları düzenle. Masaüstü görünümü etkilenmez.
- **Yalnızca masaüstü tasarımı değiştirmek için:** `web/src/components/desktop/` altındaki dosyaları düzenle. Mobil görünümü etkilenmez.
- **İş mantığı, API veya filtre kuralları için:** `web/src/hooks/useOperatorCalendar.ts` ve `web/src/lib/filters.ts` dosyalarını düzenle; her iki tasarım otomatik olarak aynı veriyi kullanır.
- `ReservationDetailSheet`, `useIsDesktop()` sayesinde her ekranda yalnızca bir kez mount edilir (çift API isteği veya çift `Escape` dinleyicisi oluşmaz).
