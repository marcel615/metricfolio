document.addEventListener('DOMContentLoaded', () => {
  // 비교군 입력 행 추가
  const add = document.querySelector('[data-add-group]');
  if (add) {
    add.addEventListener('click', () => {
      const groups = document.getElementById('groups');
      const row = groups.querySelector('.group-row').cloneNode(true);
      row.querySelectorAll('input').forEach((i) => { i.value = ''; });
      groups.appendChild(row);
    });
  }
  // 과제 선택 시 비교 화면 갱신
  document.querySelectorAll('[data-autosubmit]').forEach((el) => {
    el.addEventListener('change', () => {
      el.form.querySelectorAll('select:not([data-autosubmit])').forEach((s) => { s.value = ''; });
      el.form.submit();
    });
  });
  // 검증·미리보기 진행 중에는 주기적으로 갱신
  const refresh = document.body.dataset.refresh;
  if (refresh) {
    setTimeout(() => window.location.reload(), Number(refresh) * 1000);
  }
});
