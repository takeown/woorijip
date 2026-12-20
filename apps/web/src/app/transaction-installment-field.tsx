import { useId } from "react";

export function TransactionInstallmentField({ months }: { months?: number | null }) {
  const id = useId();
  return (
    <div>
      <label className="block text-sm font-medium text-stone-700" htmlFor={id}>
        할부 개월 <span className="font-normal text-stone-500">(선택)</span>
      </label>
      <input
        aria-describedby={`${id}-hint`}
        className="mt-2 min-h-11 w-full rounded-xl border border-stone-300 bg-white px-3 py-2.5 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
        defaultValue={months ?? ""}
        id={id}
        inputMode="numeric"
        min={2}
        name="installmentMonths"
        placeholder="예: 3"
        step={1}
        type="number"
      />
      <p className="mt-2 text-xs text-stone-600" id={`${id}-hint`}>
        할부 거래는 금액에 구매 총액을 입력해 주세요.
      </p>
    </div>
  );
}
