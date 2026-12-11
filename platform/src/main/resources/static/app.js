document.addEventListener('DOMContentLoaded', () => {
  // 과제만 바꾸고 좌우 비교 대상(실험·회차)은 유지한다. 서버가 같은 실험·회차의 해당 과제 실행을 찾는다.
  document.querySelectorAll('[data-autosubmit]').forEach((el) => {
    el.addEventListener('change', () => el.form.submit());
  });
  // 텍스트 복사 버튼: data-copy="#대상"
  document.querySelectorAll('[data-copy]').forEach((button) => {
    button.addEventListener('click', async () => {
      const source = document.querySelector(button.dataset.copy);
      if (!source) { return; }
      const text = source.textContent;
      try {
        await navigator.clipboard.writeText(text);
      } catch {
        const area = document.createElement('textarea');
        area.value = text;
        document.body.appendChild(area);
        area.select();
        document.execCommand('copy');
        area.remove();
      }
      const label = button.dataset.label || button.textContent;
      button.dataset.label = label;
      button.textContent = '복사됨';
      setTimeout(() => { button.textContent = label; }, 1500);
    });
  });
  // 검증·미리보기 진행 중에는 주기적으로 갱신
  const refresh = document.body.dataset.refresh;
  if (refresh) {
    setTimeout(() => window.location.reload(), Number(refresh) * 1000);
  }
});
