import { createApp } from 'vue';
import './style.css';
import App from './App.vue';
import { enableDraggableDialogs } from './utils/draggableDialogs';

enableDraggableDialogs();
createApp(App).mount('#app');
