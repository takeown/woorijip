import { readFileSync } from "node:fs";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, expect, test, vi } from "vitest";
import PrivacySettingsPage from "./page";

vi.mock("next/navigation", () => ({
  usePathname: () => "/privacy/settings",
}));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

test("opens third-party notices outside the consent form in a new tab", async () => {
  vi.stubGlobal("fetch", vi.fn<typeof fetch>().mockResolvedValue(
    Response.json({
      id: 1,
      displayName: "테스트 사용자",
      householdId: 10,
      privacyConsent: { privacyPolicyAgreed: true, aiOverseasTransferAgreed: false },
    }),
  ));

  render(<PrivacySettingsPage />);

  const link = await screen.findByRole("link", { name: /오픈소스 라이선스/ });
  expect(link.getAttribute("href")).toBe("/third-party-notices.txt");
  expect(link.getAttribute("target")).toBe("_blank");
  expect(link.closest("form")).toBeNull();
});

test("publishes web library notices and the full MaruBuri license", () => {
  const notices = readFileSync("public/third-party-notices.txt", "utf8");
  const fontLicense = readFileSync("src/app/fonts/OFL.txt", "utf8");

  for (const name of ["Next.js", "React", "React DOM", "Tailwind CSS"]) {
    expect(notices).toContain(name);
  }
  expect(notices).toContain("Permission is hereby granted, free of charge");
  expect(notices).toContain(fontLicense.trim());
});
