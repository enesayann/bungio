import type { MetadataRoute } from "next";

export default function manifest(): MetadataRoute.Manifest {
  return {
    name: "Villagov — Sapanca Rezervasyon",
    short_name: "Villagov",
    description: "Sapanca villa ve bungalov rezervasyon, kapora ve misafir takip paneli.",
    start_url: "/calendar",
    display: "standalone",
    background_color: "#FAFAF9",
    theme_color: "#14532D",
    lang: "tr",
    orientation: "portrait-primary",
  };
}
