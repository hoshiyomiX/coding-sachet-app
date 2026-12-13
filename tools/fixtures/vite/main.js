const count = document.querySelector('#count')
count.onclick = () => count.textContent = Number(count.textContent) + 1
document.querySelector('form').onsubmit = event => {
  event.preventDefault()
  document.querySelector('#result').textContent = document.querySelector('#name').value
}
