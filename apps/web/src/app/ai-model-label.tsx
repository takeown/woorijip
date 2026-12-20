export function AiModelLabel({ model }: { model?: string }) {
  const id = model?.trim();
  if (!id) return null;

  const name = id.replace(/^gpt-([\d.]+)-([a-z]+)$/, (_, version, family) =>
    `GPT-${version} ${family[0].toUpperCase()}${family.slice(1)}`,
  );

  return (
    <span className="ml-auto min-w-0 text-right font-ui text-xs text-stone-600 [overflow-wrap:anywhere]">
      {name}
    </span>
  );
}
