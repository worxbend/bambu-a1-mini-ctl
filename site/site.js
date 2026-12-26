// Three comforts. The pages work without them.

// the menu of the documentation: open beside the text, closed above it
const menu = document.querySelector('.menu details');
if (menu) {
  const beside = matchMedia('(min-width: 60rem)');
  const fit = () => { menu.open = beside.matches; };
  fit();
  beside.addEventListener('change', fit);
}

// a moving picture can be stopped
for (const image of document.querySelectorAll('img[src$="/whole-job.svg"]')) {
  const moving = image.getAttribute('src');
  const still = moving.replace('whole-job', 'dashboard');
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'motion';
  button.textContent = 'Pause the picture';
  button.addEventListener('click', () => {
    const paused = image.getAttribute('src') === moving;
    image.src = paused ? still : moving;
    button.textContent = paused ? 'Play the picture' : 'Pause the picture';
  });
  (image.closest('figure').querySelector('figcaption') ?? image.closest('figure')).append(button);
}

// commands can be copied
for (const block of navigator.clipboard ? document.querySelectorAll('pre[data-copy]') : []) {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'copy';
  button.textContent = 'Copy';
  button.setAttribute('aria-live', 'polite');
  button.addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(block.textContent);
      button.textContent = 'Copied';
    } catch {
      button.textContent = 'Not allowed';
    }
    setTimeout(() => { button.textContent = 'Copy'; }, 2000);
  });
  const frame = document.createElement('div');
  frame.className = 'code';
  block.replaceWith(frame);
  frame.append(block, button);
}
